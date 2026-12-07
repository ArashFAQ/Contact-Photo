package app.contactphotos

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
}
