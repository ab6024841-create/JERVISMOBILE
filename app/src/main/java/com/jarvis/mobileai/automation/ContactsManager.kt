package com.jarvis.mobileai.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import com.jarvis.mobileai.utils.PermissionHelper

class ContactsManager(private val context: Context) {

    data class ContactMatch(val name: String, val phoneNumber: String)

    fun findContact(queryName: String): ContactMatch? {
        if (!PermissionHelper.hasContactsPermission(context)) return null

        val target = queryName.trim().lowercase()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        var bestPartial: ContactMatch? = null

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                val number = cursor.getString(numIdx) ?: continue
                val lowerName = name.lowercase()
                if (lowerName == target) {
                    return ContactMatch(name, number)
                }
                if (bestPartial == null && lowerName.contains(target)) {
                    bestPartial = ContactMatch(name, number)
                }
            }
        }
        return bestPartial
    }

    /**
     * Must ONLY be called after SafetyGatekeeper has obtained explicit user confirmation.
     */
    fun placeCall(phoneNumber: String): Boolean {
        val sanitized = phoneNumber.replace(Regex("""[^0-9+*#]"""), "")
        val uri = Uri.parse("tel:$sanitized")
        return if (PermissionHelper.hasCallPermission(context)) {
            val callIntent = Intent(Intent.ACTION_CALL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(callIntent)
            true
        } else {
            val dialIntent = Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(dialIntent)
            false
        }
    }
}
