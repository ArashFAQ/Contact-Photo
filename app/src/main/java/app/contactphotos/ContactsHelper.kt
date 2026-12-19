package app.contactphotos

import android.content.ContentResolver
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.ContentUris
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.media.FaceDetector
import android.net.Uri
import android.util.Base64
import java.security.MessageDigest
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import java.io.ByteArrayOutputStream

class PhoneContact(
    val id: Long,
    val name: String,
    val keys: MutableSet<String>,
    val photoUri: String?,
    val raws: MutableSet<String> = mutableSetOf()
)

object ContactsHelper {
    // Contacts created by messengers are read-only; never write photos to them.
    private val blocked = setOf(
        "com.whatsapp", "org.telegram.messenger", "org.telegram.messenger.web",
        "com.instagram.android", "com.viber.voip", "org.thoughtcrime.securesms",
        "com.google.android.apps.tachyon", "com.facebook.auth.login"
    )

    fun searchNumbers(cr: ContentResolver, query: String): List<PhoneContact> {
        val fields = arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.PHOTO_URI)
        val filter = if (query.any { it.isLetter() }) query else SingleNumber.digits(query)
        val uri = if (filter.isEmpty()) Phone.CONTENT_URI else Uri.withAppendedPath(
            Phone.CONTENT_FILTER_URI, Uri.encode(filter))
        val limit = if (filter.isEmpty()) 12 else 30
        val rows = linkedMapOf<Pair<Long, String>, PhoneContact>()
        val order = if (filter.isEmpty()) "contact_last_updated_timestamp DESC" else Phone.DISPLAY_NAME + " ASC"
        cr.query(uri, fields, null, null, order)?.use { cursor ->
            while (rows.size < limit && cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val raw = cursor.getString(2) ?: continue
                val digits = SingleNumber.digits(raw)
                if (digits.length < 7) continue
                rows[id to digits] = PhoneContact(id, cursor.getString(1) ?: raw,
                    mutableSetOf(Phones.key(raw)), cursor.getString(3), mutableSetOf(raw))
            }
        } ?: error("contacts unavailable")
        return rows.values.toList()
    }

    fun load(cr: ContentResolver): List<PhoneContact> {
        val map = LinkedHashMap<Long, PhoneContact>()
        val cols = arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.PHOTO_URI)
        cr.query(Phone.CONTENT_URI, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val pc = map.getOrPut(id) { PhoneContact(id, c.getString(1) ?: "", mutableSetOf(), c.getString(3)) }
                val raw = c.getString(2) ?: ""
                val k = Phones.key(raw)
                if (k.length >= 7) { pc.keys.add(k); pc.raws.add(raw) }
            }
        }
        return map.values.toList()
    }

    private fun pickRawContact(cr: ContentResolver, contactId: Long): Long? {
        var best: Long? = null
        var bestRank = Int.MAX_VALUE
        cr.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID, ContactsContract.RawContacts.ACCOUNT_TYPE),
            "${ContactsContract.RawContacts.CONTACT_ID}=? AND ${ContactsContract.RawContacts.DELETED}=0",
            arrayOf(contactId.toString()), null
        )?.use { c ->
            while (c.moveToNext()) {
                val type = c.getString(1)
                if (type in blocked) continue
                val rank = if (type == "com.google") 0 else 1
                if (rank < bestRank) { bestRank = rank; best = c.getLong(0) }
            }
        }
        return best
    }

    fun prepareJpeg(path: String): ByteArray? {
        var bmp = BitmapFactory.decodeFile(path) ?: return null
        // Phone apps show a full-screen photo (e.g. on calls) only for big images,
        // so scale small ones up to 1080 px. Android clamps to its own maximum.
        val target = 1080
        val m = maxOf(bmp.width, bmp.height)
        if (m < target) {
            val sc = target.toFloat() / m
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * sc).toInt(), (bmp.height * sc).toInt(), true)
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
        return out.toByteArray()
    }

    fun writePhoto(cr: ContentResolver, contactId: Long, jpeg: ByteArray): Boolean {
        return try {
            val raw = pickRawContact(cr, contactId) ?: return false
            val uri = Uri.withAppendedPath(
                ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, raw),
                ContactsContract.RawContacts.DisplayPhoto.CONTENT_DIRECTORY
            )
            val afd = cr.openAssetFileDescriptor(uri, "rw") ?: return false
            afd.use { a -> a.createOutputStream().use { it.write(jpeg) } }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun thumbFromFile(path: String): Bitmap? =
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 4 })

    fun thumbFromUri(cr: ContentResolver, uri: String): Bitmap? = try {
        cr.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it) }
    } catch (e: Exception) { null }

    // ---------- diagnostics (read-only) ----------
    private val dataCols = setOf(
        "_id", "raw_contact_id", "mimetype", "is_read_only", "account_type", "account_name",
        "data1", "data2", "data3", "data4", "data5", "data6", "data7", "data8", "data9",
        "data10", "data11", "data12", "data13", "data14", "data15",
        "sync1", "sync2", "sync3", "sync4"
    )

    private fun dumpTable(
        cr: ContentResolver, uri: Uri, sel: String, args: Array<String>,
        tag: String, onlyCols: Set<String>?, sb: StringBuilder
    ) {
        cr.query(uri, null, sel, args, null)?.use { c ->
            while (c.moveToNext()) {
                val mimeIdx = c.getColumnIndex("mimetype")
                val mime = if (mimeIdx >= 0) (c.getString(mimeIdx) ?: "") else ""
                val limit = if (mime.contains("card")) 3000 else 80
                sb.append("[").append(tag).append("] ")
                for (i in 0 until c.columnCount) {
                    val col = c.getColumnName(i)
                    if (onlyCols != null && col !in onlyCols) continue
                    val v: String = when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> continue
                        Cursor.FIELD_TYPE_BLOB -> "[blob ${c.getBlob(i)?.size ?: 0}B]"
                        else -> c.getString(i) ?: continue
                    }
                    if (v.isEmpty()) continue
                    sb.append(col).append("=").append(if (v.length > limit) v.take(limit) + "..." else v).append("; ")
                }
                sb.append("\n")
            }
        }
    }

    /** Lists every stored field of up to 3 contacts matching the name. Changes nothing. */
    fun dump(cr: ContentResolver, nameQuery: String): String {
        val ids = mutableListOf<Pair<Long, String>>()
        cr.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME),
            "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?", arrayOf("%$nameQuery%"), null
        )?.use { c -> while (c.moveToNext() && ids.size < 3) ids.add(c.getLong(0) to (c.getString(1) ?: "")) }
        if (ids.isEmpty()) return "مخاطبی با این اسم پیدا نشد"
        val sb = StringBuilder()
        for ((id, name) in ids) {
            sb.append("=== contact ").append(id).append(" : ").append(name).append("\n")
            val a = arrayOf(id.toString())
            dumpTable(cr, ContactsContract.Contacts.CONTENT_URI, "${ContactsContract.Contacts._ID}=?", a, "CONTACT", null, sb)
            dumpTable(cr, ContactsContract.RawContacts.CONTENT_URI, "${ContactsContract.RawContacts.CONTACT_ID}=?", a, "RAW", null, sb)
            dumpTable(cr, ContactsContract.Data.CONTENT_URI, "${ContactsContract.Data.CONTACT_ID}=?", a, "DATA", dataCols, sb)
        }
        return sb.toString()
    }

    class CardReport(val text: String, val bitmap: Bitmap?)

    /** Full details of the Samsung profile_card row (read-only). Never throws. */
    fun profileCardReport(cr: ContentResolver, nameQuery: String): CardReport {
        val sb = StringBuilder()
        var bmp: Bitmap? = null
        try {
            // 1) find matching contacts (same query the basic dump uses)
            val ids = mutableListOf<Pair<Long, String>>()
            cr.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME),
                "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?", arrayOf("%$nameQuery%"), null
            )?.use { c -> while (c.moveToNext() && ids.size < 5) ids.add(c.getLong(0) to (c.getString(1) ?: "")) }
            if (ids.isEmpty()) return CardReport("مخاطبی با این اسم پیدا نشد", null)

            // 2) read the card row of each, using only columns that are known to exist
            val cols = arrayOf("_id", "raw_contact_id", "data1", "data2", "data3", "data14", "data15")
            for ((id, name) in ids) {
                var found = false
                cr.query(
                    ContactsContract.Data.CONTENT_URI, cols,
                    "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                    arrayOf(id.toString(), "vnd.sec.cursor.item/profile_card"), null
                )?.use { c ->
                    while (c.moveToNext()) {
                        found = true
                        sb.append("contact=").append(id).append(" name=").append(name)
                            .append(" raw=").append(c.getString(1)).append(" row=").append(c.getString(0)).append("\n")
                        sb.append("data1 (full): ").append(c.getString(2)).append("\n")
                        sb.append("data2=").append(c.getString(3)).append(" data3=").append(c.getString(4))
                            .append(" data14=").append(c.getString(5)).append("\n")
                        val blob = c.getBlob(6)
                        if (blob == null) {
                            sb.append("blob: none\n")
                        } else {
                            val head = blob.take(8).joinToString(" ") { b -> "%02x".format(b.toInt() and 0xff) }
                            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(blob, 0, blob.size, o)
                            val sha = Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest(blob), Base64.NO_WRAP)
                            sb.append("blob: ").append(blob.size).append(" bytes, head=").append(head)
                                .append(", image=").append(if (o.outWidth > 0) "${o.outWidth}x${o.outHeight} ${o.outMimeType}" else "not decodable")
                                .append(", sha1=").append(sha).append("\n")
                            if (bmp == null && o.outWidth > 0) {
                                var sample = 1
                                while (o.outWidth / sample > 1200 || o.outHeight / sample > 1200) sample *= 2
                                bmp = BitmapFactory.decodeByteArray(blob, 0, blob.size,
                                    BitmapFactory.Options().apply { inSampleSize = sample })
                            }
                        }
                        sb.append("\n")
                    }
                }
                if (!found) sb.append("contact=").append(id).append(" name=").append(name).append(": no profile card\n\n")
            }
        } catch (e: Throwable) {
            sb.append("خطا: ").append(e.javaClass.simpleName).append(": ").append(e.message)
        }
        return CardReport(sb.toString(), bmp)
    }

    // ---------- profile card experiments (guarded: only contacts named test / تست) ----------
    private const val CARD_MIME = "vnd.sec.cursor.item/profile_card"

    private fun findContacts(cr: ContentResolver, q: String, limit: Int): List<Pair<Long, String>> {
        val ids = mutableListOf<Pair<Long, String>>()
        cr.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME),
            "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?", arrayOf("%$q%"), null
        )?.use { c -> while (c.moveToNext() && ids.size < limit) ids.add(c.getLong(0) to (c.getString(1) ?: "")) }
        return ids
    }

    private fun describeFile(cr: ContentResolver, fid: String): String = try {
        val uri = Uri.parse("content://com.android.contacts/display_photo/$fid")
        val afd = cr.openAssetFileDescriptor(uri, "r")
        if (afd == null) "cannot open" else afd.use { a ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            a.createInputStream().use { BitmapFactory.decodeStream(it, null, o) }
            "${o.outWidth}x${o.outHeight} ${o.outMimeType} ${a.length} bytes"
        }
    } catch (e: Throwable) {
        "error ${e.javaClass.simpleName}: ${e.message}"
    }

    /** What the file ids stored in data2 / data3 of the card row point to. */
    fun cardFilesReport(cr: ContentResolver, q: String): String {
        val sb = StringBuilder()
        try {
            val list = findContacts(cr, q, 3)
            if (list.isEmpty()) return "مخاطبی با این اسم پیدا نشد"
            for ((id, name) in list) {
                sb.append("contact=").append(id).append(" ").append(name).append("\n")
                val count = cardCount(cr, id)
                if (count > 1) sb.append("هشدار: $count کارت موجود است. حذف و جایگزینی متوقف شد.\n")
                var any = false
                cr.query(
                    ContactsContract.Data.CONTENT_URI, arrayOf("data2", "data3"),
                    "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                    arrayOf(id.toString(), CARD_MIME), null
                )?.use { c ->
                    while (c.moveToNext()) {
                        any = true
                        for (i in 0..1) {
                            val fid = c.getString(i) ?: continue
                            sb.append(if (i == 0) "برش کارت (data2) " else "عکس کامل (data3) ").append(fid).append(": ").append(describeFile(cr, fid)).append("\n")
                        }
                    }
                }
                if (!any) sb.append("no profile card\n")
                sb.append("\n")
            }
        } catch (e: Throwable) {
            sb.append("خطا: ").append(e.javaClass.simpleName).append(": ").append(e.message)
        }
        return sb.toString()
    }

    private fun guardTarget(cr: ContentResolver, q: String): Pair<Long, String>? {
        val list = findContacts(cr, q, 5)
        val exact = list.filter { it.second.equals(q.trim(), true) }
        val pick = when {
            exact.size == 1 -> exact[0]
            list.size == 1 -> list[0]
            else -> return null
        }
        val n = pick.second
        return if (n.contains("test", true) || n.contains("تست")) pick else null
    }

    private const val GUARD_MSG =
        "برای ایمنی فقط روی یک مخاطب که اسمش test یا تست دارد کار می‌کنم و باید دقیقاً یک مخاطب با آن اسم باشد."

    /** Writes a profile card (like Samsung's) from the test contact's own photo, then reads it back. */
    // ---------- full-screen card (Samsung) used by the sync ----------
    fun contactsWithCard(cr: ContentResolver): Set<Long> {
        val set = HashSet<Long>()
        try {
            cr.query(
                ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data.CONTACT_ID),
                "${ContactsContract.Data.MIMETYPE}=?", arrayOf(CARD_MIME), null
            )?.use { c -> while (c.moveToNext()) set.add(c.getLong(0)) }
        } catch (_: Throwable) {
        }
        return set
    }

    fun cardThumb(cr: ContentResolver, contactId: Long): Bitmap? = try {
        cr.query(
            ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data.DATA15),
            "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(contactId.toString(), CARD_MIME), null
        )?.use { c ->
            if (c.moveToFirst()) c.getBlob(0)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } else null
        }
    } catch (_: Throwable) {
        null
    }

    /** X position (in source pixels) of the biggest face, or null. Uses Android's built-in detector. */
    private fun faceCenterX(src: Bitmap, ultra: Boolean): Float? {
        return try {
            val longest = maxOf(src.width, src.height).toFloat()
            val scale = minOf(1f, (if (ultra) 1024f else 640f) / longest)
            val w = maxOf(2, (src.width * scale).toInt() and 1.inv())
            val h = maxOf(2, (src.height * scale).toInt())
            val small = Bitmap.createScaledBitmap(src, w, h, true).copy(Bitmap.Config.RGB_565, false) ?: return null
            val faces = arrayOfNulls<FaceDetector.Face>(5)
            val n = FaceDetector(w, h, 5).findFaces(small, faces)
            var bestDist = 0f
            var bestX: Float? = null
            for (i in 0 until n) {
                val f = faces[i] ?: continue
                if (f.confidence() < 0.4f) continue
                if (f.eyesDistance() > bestDist) {
                    val pt = PointF()
                    f.getMidPoint(pt)
                    bestDist = f.eyesDistance()
                    bestX = pt.x * src.width / w
                }
            }
            bestX
        } catch (_: Throwable) {
            null
        }
    }

    fun pixelArea(path: String): Long {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        return maxOf(0, o.outWidth).toLong() * maxOf(0, o.outHeight).toLong()
    }

    fun dimsOfFile(path: String): String {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        return if (o.outWidth > 0) "${o.outWidth}x${o.outHeight}" else "?"
    }

    fun dimsOfUri(cr: ContentResolver, uri: String): String = try {
        cr.openInputStream(Uri.parse(uri))?.use { st ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(st, null, o)
            if (o.outWidth > 0) "${o.outWidth}x${o.outHeight}" else "?"
        } ?: "?"
    } catch (_: Throwable) {
        "?"
    }

    private class CardParts(val json: String, val thumb: ByteArray, val crop: ByteArray, val full: ByteArray)

    private fun jpegBytes(b: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    // One UI uses full-image coordinates for crop_rect and card pixels for square_crop_rect.
    private fun samsungParts(src: Bitmap, report: StringBuilder?): CardParts {
        val (w, h, x, y, cw, ch) = CardSize.layout(src.width, src.height, faceCenterX(src, true))
        val full = Bitmap.createScaledBitmap(src, w, h, true)
        // Use the source crop directly when possible, avoiding a downscale followed by enlargement.
        val left = (x.toLong()*src.width/w).toInt()
        val top = (y.toLong()*src.height/h).toInt()
        val rw = Math.round(cw.toFloat()*src.width/w).coerceIn(1, src.width-left)
        val rh = Math.round(ch.toFloat()*src.height/h).coerceIn(1, src.height-top)
        val crop = if (rw <= 1080 && rh <= 2340) {
            val pixels = IntArray(rw*rh)
            src.getPixels(pixels, 0, rw, left, top, rw, rh)
            val scaled = CardDetail.enlarge(pixels, rw, rh, 1080, 2340)
            Bitmap.createBitmap(scaled, 1080, 2340, Bitmap.Config.ARGB_8888)
        } else {
            Bitmap.createBitmap(1080,2340,Bitmap.Config.ARGB_8888).also { target ->
                android.graphics.Canvas(target).drawBitmap(src,
                    android.graphics.Rect(left,top,left+rw,top+rh), android.graphics.Rect(0,0,1080,2340),
                    android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            }
        }
        report?.append("برش از منبع: ${rw}×${rh}\n")
        val thumb = Bitmap.createScaledBitmap(crop, 166, 360, true)
        val json = """{"crop_rect":[$x,$y,${x+cw},${y+ch}],"square_crop_rect":[0,708,1080,1788],"name_color":"adaptive,-16777216"}"""
        report?.append("برش قبل از ذخیره: 1080×2340\nعکس کامل: ${w}×${h}\n")
        return CardParts(json, jpegBytes(thumb, 90), jpegBytes(crop, 99), jpegBytes(full, 99))
    }

    private fun buildCardParts(src: Bitmap, ultra: Boolean, report: StringBuilder?): CardParts {
        if (ultra) return samsungParts(src, report)
        val w = src.width
        val h = src.height
        // coordinates in Samsung's 640-px-tall space
        val sw640 = maxOf(1, Math.round(w * 640f / h))
        val cw640 = minOf(296, sw640)
        var cx640 = (sw640 - cw640) / 2
        // keep the face inside the narrow card: centre the crop on the largest detected face
        faceCenterX(src, ultra)?.let { fx ->
            cx640 = Math.round(fx * 640f / h - cw640 / 2f).coerceIn(0, maxOf(0, sw640 - cw640))
        }
        // the same region, cut from the full-resolution source
        val srcCw = maxOf(1, Math.round(cw640 * h / 640f)).coerceAtMost(w)
        val srcCx = maxOf(0, Math.round(cx640 * h / 640f)).coerceAtMost(w - srcCw)
        val region = Bitmap.createBitmap(src, srcCx, 0, srcCw, h)
        val outH = h.coerceIn(640, 1080)
        val outW = maxOf(1, Math.round(srcCw * outH / h.toFloat()))
        val crop = Bitmap.createScaledBitmap(region, outW, outH, true)
        val small = Bitmap.createScaledBitmap(region, 166, 360, true)
        val full = Bitmap.createScaledBitmap(src, sw640, 640, true)
        val json = "{\"crop_rect\":[$cx640,0,${cx640 + cw640},640],\"square_crop_rect\":[0,126,$cw640,${126 + cw640 - 1}]," +
                "\"name_color\":\"adaptive,-15509627\"}"
        report?.append("برش قبل از ذخیره: ${crop.width}×${crop.height}\n")
        report?.append("عکس کامل قبل از ذخیره: ${full.width}×${full.height}\n")
        return CardParts(json, jpegBytes(small, 90), jpegBytes(crop, 95), jpegBytes(full, 92))
    }

    private fun decodeCard(path: String): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        options.inSampleSize = CardSize.sample(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(path, options)
    }

    fun preview(path: String): Bitmap? {
        val src = decodeCard(path) ?: return null
        val bytes = samsungParts(src, null).crop
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    fun currentCard(cr: ContentResolver, id: Long): Bitmap? {
        val file = cr.query(ContactsContract.Data.CONTENT_URI, arrayOf("data2"),
            "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(id.toString(), CARD_MIME), null)?.use {
            if (it.count == 1 && it.moveToFirst()) it.getLong(0) else null
        } ?: return null
        val uri = ContentUris.withAppendedId(ContactsContract.DisplayPhoto.CONTENT_URI, file)
        return cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
    }

    fun writeCard(cr: ContentResolver, contactId: Long, path: String, replace: Boolean, ultra: Boolean): Boolean {
        val src = decodeCard(path) ?: return false
        return saveCard(cr, contactId, src, replace, ultra)
    }

    private fun saveCard(cr: ContentResolver, contactId: Long, src: Bitmap, replace: Boolean, ultra: Boolean, report: StringBuilder? = null): Boolean {
        var tempA: Long? = null
        var tempB: Long? = null
        try {
            if (cardCount(cr, contactId) != (if (replace) 1 else 0)) return false
            val raw = pickRawContact(cr, contactId) ?: return false
            val parts = buildCardParts(src, ultra, report)
            val thumb = parts.thumb
            val json = parts.json
            val cropBytes = parts.crop
            val fullBytes = parts.full
            val direct = ultra && android.os.Build.MANUFACTURER.equals("samsung", true)
            val (cropId, fullId) = if (direct) {
                val staging = newStagingContact(cr)
                tempA = ContentUris.parseId(staging)
                stageSamsung(cr, staging, parts, report)
            } else {
                val a = storePhotoFile(cr, cropBytes) ?: return false
                tempA = a.first
                val b = storePhotoFile(cr, fullBytes) ?: return false
                tempB = b.first
                a.second to b.second
            }
            val sha = Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest(fullBytes), Base64.NO_WRAP)
            val ops = arrayListOf<ContentProviderOperation>()
            ops.add(ContentProviderOperation.newAssertQuery(ContactsContract.Data.CONTENT_URI)
                .withSelection("${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                    arrayOf(contactId.toString(), CARD_MIME))
                .withExpectedCount(if (replace) 1 else 0).build())
            if (replace) {
                ops.add(ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection("${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                        arrayOf(contactId.toString(), CARD_MIME))
                    .withExpectedCount(1).build())
            }
            val v = ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, raw)
                put(ContactsContract.Data.MIMETYPE, CARD_MIME)
                put(ContactsContract.Data.DATA1, json)
                put(ContactsContract.Data.DATA2, cropId)
                put(ContactsContract.Data.DATA3, fullId)
                put(ContactsContract.Data.DATA14, sha)
                put(ContactsContract.Data.DATA15, thumb)
            }
            ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValues(v).build())
            return cr.applyBatch(ContactsContract.AUTHORITY, ops).last().uri != null
        } catch (e: Throwable) {
            return false
        } finally {
            for (t in listOfNotNull(tempA, tempB)) {
                try { cr.delete(ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, t), null, null) } catch (_: Throwable) {}
            }
        }
    }

    /** Stores a JPEG in the photo store through a throw-away local contact. Returns (tempRawId, fileId). */
    private fun storePhotoFile(cr: ContentResolver, jpeg: ByteArray, stream: Boolean = jpeg.size > 512 * 1024): Pair<Long, Long>? {
        val rawUri = cr.insert(ContactsContract.RawContacts.CONTENT_URI, ContentValues().apply {
            putNull(ContactsContract.RawContacts.ACCOUNT_TYPE)
            putNull(ContactsContract.RawContacts.ACCOUNT_NAME)
        }) ?: return null
        val rawId = ContentUris.parseId(rawUri)
        var keep = false
        try {
            if (!stream) {
                val values = ContentValues().apply {
                    put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                    put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE)
                    put(ContactsContract.CommonDataKinds.Photo.PHOTO, jpeg)
                }
                cr.insert(ContactsContract.Data.CONTENT_URI, values) ?: return null
            } else {
                // Stream large JPEGs through DisplayPhoto instead of a Binder transaction.
                val uri = Uri.withAppendedPath(rawUri, ContactsContract.RawContacts.DisplayPhoto.CONTENT_DIRECTORY)
                cr.openOutputStream(uri, "rw")?.use { it.write(jpeg) } ?: return null
            }
            // The provider decodes the pipe asynchronously.
            repeat(40) {
                cr.query(ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data.DATA14),
                    "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                    arrayOf(rawId.toString(), ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE), null
                )?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) {
                        val id = c.getLong(0)
                        if (id > 0) {
                            keep = true
                            return rawId to id
                        }
                    }
                }
                Thread.sleep(50)
            }
            return null
        } finally {
            if (!keep) runCatching { cr.delete(rawUri, null, null) }
        }
    }

    // One UI's editor uses the raw contact ID for the file URI and the Data ID for readback.
    private fun newStagingContact(cr: ContentResolver): Uri {
        return cr.insert(ContactsContract.RawContacts.CONTENT_URI, ContentValues().apply {
            putNull(ContactsContract.RawContacts.ACCOUNT_TYPE)
            putNull(ContactsContract.RawContacts.ACCOUNT_NAME)
            put(ContactsContract.RawContacts.AGGREGATION_MODE, ContactsContract.RawContacts.AGGREGATION_MODE_DISABLED)
        }) ?: error("ساخت مخاطب موقت ناموفق بود")
    }

    // Only attach verified files to the real contact, in the existing atomic batch.
    private fun stageSamsung(cr: ContentResolver, rawUri: Uri, parts: CardParts, report: StringBuilder?): Pair<Long, Long> {
        val rawId = ContentUris.parseId(rawUri)
        check(rawId > 0)
        val row = cr.insert(ContactsContract.Data.CONTENT_URI, ContentValues().apply {
            put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
            put(ContactsContract.Data.MIMETYPE, CARD_MIME)
            put(ContactsContract.Data.DATA1, parts.json)
            put(ContactsContract.Data.DATA15, parts.thumb)
        }) ?: error("insert")
        for ((column, bytes) in listOf("data2" to parts.crop, "data3" to parts.full)) {
            report?.append("نوشتن $column: ")
            val target = ContactsContract.AUTHORITY_URI.buildUpon()
                .appendPath("profile_card_file").appendPath(rawId.toString())
                .appendQueryParameter("storageColumn", column).build()
            val fd = cr.openAssetFileDescriptor(target, "w") ?: error("open")
            fd.use { it.createOutputStream().use { output -> output.write(bytes) } }
            report?.append("$column: ارسال ${bytes.size} بایت\n")
        }
        val ids = mutableListOf<Long>()
        for (column in listOf("data2", "data3")) {
            var fileId = 0L
            for (attempt in 0 until 30) {
                cr.query(row, arrayOf(column), null, null, null)?.use {
                    if (it.moveToFirst() && !it.isNull(0)) fileId = it.getLong(0)
                }
                if (fileId > 0) break
                Thread.sleep(100)
            }
            check(fileId > 0) { "شناسه فایل ثبت نشد" }
            val result = describeFile(cr, fileId.toString())
            report?.append("$column پس از ذخیره: $result\n")
            val bytes = if (column == "data2") parts.crop else parts.full
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            check(result.startsWith("${bounds.outWidth}x${bounds.outHeight} "))
            ids.add(fileId)
        }
        return ids[0] to ids[1]
    }

    @Synchronized
    fun probeSamsungCard(cr: ContentResolver, uri: Uri): String {
        if (!android.os.Build.MANUFACTURER.equals("samsung", true)) return "این آزمایش ویژه سامسونگ است"
        val report = StringBuilder("آزمایش مستقیم سامسونگ • مخاطب موقت\n")
        val src = galleryBitmap(cr, uri, report) ?: return "خواندن عکس گالری ناموفق بود"
        val parts = samsungParts(src, report)
        val rawUri = newStagingContact(cr)
        try {
            stageSamsung(cr, rawUri, parts, report)
        } catch (e: SecurityException) {
            report.append("دسترسی رد شد (SecurityException)\n")
        } catch (e: Exception) {
            report.append("خطا: ${e.javaClass.simpleName}\n")
        } finally {
            val removed = runCatching { cr.delete(rawUri, null, null) > 0 }.getOrDefault(false)
            report.append(if (removed) "مخاطب موقت حذف شد" else "هشدار: حذف مخاطب موقت تأیید نشد")
        }
        return report.toString()
    }

    @Synchronized
    fun compareStorage(cr: ContentResolver, uri: Uri): String {
        val report = StringBuilder("آزمایش با مخاطب‌های موقت\n")
        val src = galleryBitmap(cr, uri, report) ?: return "خواندن عکس ناموفق بود"
        report.append("ورودی پردازش: ${src.width}×${src.height}\n")
        val parts = samsungParts(src, report)
        runCatching {
            cr.query(ContactsContract.DisplayPhoto.CONTENT_MAX_DIMENSIONS_URI,
                arrayOf(ContactsContract.DisplayPhoto.DISPLAY_MAX_DIM), null, null, null)?.use {
                if (it.moveToFirst()) report.append("حد اعلام‌شده عکس مخاطب: ${it.getInt(0)}\n")
            }
        }
        for ((label, bytes) in listOf("برش" to parts.crop, "کامل" to parts.full)) {
            var jpeg = bytes
            if (jpeg.size > 512 * 1024) {
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                for (quality in listOf(90, 80, 65, 50)) {
                    jpeg = jpegBytes(bitmap, quality)
                    if (jpeg.size <= 512 * 1024) break
                }
            }
            report.append("$label • ${jpeg.size} bytes\n")
            for (stream in listOf(true, false)) {
                report.append(if (stream) "DisplayPhoto: " else "Data.PHOTO: ")
                if (!stream && jpeg.size > 512 * 1024) {
                    report.append("حجم بیش از حد مجاز آزمایش\n")
                    continue
                }
                try {
                    val pair = storePhotoFile(cr, jpeg, stream)
                    if (pair == null) report.append("ناموفق") else try {
                        report.append(describeFile(cr, pair.second.toString()))
                    } finally {
                        val temp = ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, pair.first)
                        if (cr.delete(temp, null, null) == 0) report.append(" • حذف موقت ناموفق")
                    }
                } catch (e: Exception) {
                    report.append(e.javaClass.simpleName)
                }
                report.append("\n")
            }
        }
        return report.toString()
    }

    fun cardCount(cr: ContentResolver, id: Long): Int =
        cr.query(ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(id.toString(), CARD_MIME), null)?.use { it.count } ?: error("خواندن کارت ناموفق بود")

    private fun galleryBitmap(cr: ContentResolver, uri: Uri, report: StringBuilder): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        val w = options.outWidth
        val h = options.outHeight
        if (w <= 0 || h <= 0 || w.toLong() > 12L * h) return null
        report.append("فایل گالری: ${w}×${h}\n")
        val sample = CardSize.sample(w, h)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(sample)
            }
        }
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    @Synchronized
    fun createTestCard(cr: ContentResolver, q: String, ultra: Boolean, gallery: Uri? = null): String {
        if (!q.equals("test", true) && q != "تست") return GUARD_MSG
        val (id, name) = findContacts(cr, q, 2).singleOrNull() ?: return GUARD_MSG
        if (!name.equals(q, true)) return GUARD_MSG
        val count = cardCount(cr, id)
        if (count > 1) return "این مخاطب $count کارت دارد. هیچ‌کدام تغییر نکرد. از مقایسه روش‌های ذخیره استفاده کن."
        val report = StringBuilder(if (ultra) "Ultra HD\n" else "معمولی\n")
        val src = if (gallery != null) {
            galleryBitmap(cr, gallery, report) ?: return "خواندن عکس گالری ناموفق بود"
        } else {
            val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id)
            ContactsContract.Contacts.openContactPhotoInputStream(cr, uri, true)
                ?.use { BitmapFactory.decodeStream(it) } ?: return "مخاطب آزمایشی عکس ندارد"
        }
        report.append("ورودی پردازش: ${src.width}×${src.height}\n")
        if (!saveCard(cr, id, src, count == 1, ultra, report))
            return report.append("ذخیره کارت ناموفق بود").toString()
        return report.append("پس از ذخیره:\n").append(cardFilesReport(cr, name)).toString()
    }

    fun removeTestCard(cr: ContentResolver, q: String): String {
        return try {
            if (!q.equals("test", true) && q != "تست") return GUARD_MSG
            val (id, name) = findContacts(cr, q, 2).singleOrNull() ?: return GUARD_MSG
            if (!name.equals(q, true)) return GUARD_MSG
            if (cardCount(cr, id) != 1) return "حذف فقط برای یک کارت یکتا مجاز است"
            val op = ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                .withSelection("${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                    arrayOf(id.toString(), CARD_MIME)).withExpectedCount(1).build()
            cr.applyBatch(ContactsContract.AUTHORITY, arrayListOf(op))
            "کارت حذف شد"
        } catch (e: Throwable) {
            "خطا: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    // ---------- Google calling-card marker (experiment, test contacts only) ----------
    private const val GOOGLE_CARD_MIME = "vnd.android.cursor.item/calling_card"

    fun createGoogleCardMarker(cr: ContentResolver, q: String, value: Int = 16): String {
        return try {
            val (id, name) = guardTarget(cr, q) ?: return GUARD_MSG
            val raw = pickRawContact(cr, id) ?: return "حساب قابل نوشتن پیدا نشد"
            var exists = false
            cr.query(
                ContactsContract.Data.CONTENT_URI, arrayOf("_id"),
                "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                arrayOf(id.toString(), GOOGLE_CARD_MIME), null
            )?.use { exists = it.moveToFirst() }
            if (exists) return "این مخاطب از قبل calling_card دارد؛ دست نمی‌زنم"
            val v = ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, raw)
                put(ContactsContract.Data.MIMETYPE, GOOGLE_CARD_MIME)
                put(ContactsContract.Data.DATA1, value)
            }
            val uri = cr.insert(ContactsContract.Data.CONTENT_URI, v)
            "contact=$id name=$name raw=$raw\ninsert result: $uri (data1=$value)\n" +
                    "حالا Google Contacts را برای همین مخاطب باز کن و ببین مستطیل Calling Card پر شد یا نه."
        } catch (e: Throwable) {
            "خطا: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    fun removeGoogleCardMarker(cr: ContentResolver, q: String): String {
        return try {
            val (id, _) = guardTarget(cr, q) ?: return GUARD_MSG
            val n = cr.delete(
                ContactsContract.Data.CONTENT_URI,
                "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                arrayOf(id.toString(), GOOGLE_CARD_MIME)
            )
            "حذف شد: $n ردیف"
        } catch (e: Throwable) {
            "خطا: ${e.javaClass.simpleName}: ${e.message}"
        }
    }
}
