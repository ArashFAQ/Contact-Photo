package app.contactphotos

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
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
        val bmp = BitmapFactory.decodeFile(path) ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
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
}
