package com.studyplanner.app.ai

import android.Manifest
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.studyplanner.app.ai.NameMatcher.Result

/**
 * Does what a [VoiceCommand] asks. [plan] works out what to do and either does it straight away ([Plan.Say]) or,
 * for anything that costs money or messages a person, returns a [Plan.Confirm] that only runs once the person has
 * said yes. Calls and texts only ever go to saved contacts, never to a number that was spoken.
 *
 * Blocking (contacts, app list): call it off the main thread.
 */
class CommandRunner(private val context: Context) {

    sealed interface Plan {
        /** Say [text]; nothing more to do. It may be a refusal or the result of something already done. */
        data class Say(val text: String) : Plan

        /** Say [prompt], and if the answer is yes run [action] and say what it returns. */
        class Confirm(val prompt: String, val action: () -> String) : Plan
    }

    fun plan(cmd: VoiceCommand): Plan = try {
        when (cmd) {
            is VoiceCommand.OpenApp -> openApp(cmd.name)
            is VoiceCommand.OpenUrl -> openUrl(cmd.url)
            is VoiceCommand.Search -> openUrl("https://www.google.com/search?q=" + Uri.encode(cmd.query), "Searching for ${cmd.query}.")
            is VoiceCommand.Call -> call(cmd.name)
            is VoiceCommand.Text -> text(cmd.name, cmd.body)
            is VoiceCommand.Flashlight -> flashlight(cmd.on)
            is VoiceCommand.Timer -> timer(cmd.seconds)
            is VoiceCommand.Alarm -> alarm(cmd.hour, cmd.minute)
            is VoiceCommand.Volume -> volume(cmd.up)
            is VoiceCommand.Media -> media(cmd.action)
        }
    } catch (e: SecurityException) {
        Plan.Say("Android won't let me do that. Check the app's permissions.")
    } catch (e: Exception) {
        Plan.Say("Sorry, that didn't work.")
    }

    // --- apps and web ---

    private fun openApp(name: String): Plan {
        if (!canStartScreens()) return Plan.Say(NEEDS_OVERLAY)
        val pm = context.packageManager
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .distinctBy { it.activityInfo.packageName }
        val labels = launchers.map { it.loadLabel(pm).toString() }
        return when (val r = NameMatcher.find(name, labels)) {
            Result.None -> Plan.Say("I couldn't find an app called $name.")
            is Result.Many -> Plan.Say("Several apps fit $name: ${labels.slice(r.indexes.take(3)).joinToString(", ")}. Say the full name.")
            is Result.One -> {
                val intent = pm.getLaunchIntentForPackage(launchers[r.index].activityInfo.packageName)
                if (intent != null && start(intent)) Plan.Say("Opening ${labels[r.index]}.") else Plan.Say("I couldn't open ${labels[r.index]}.")
            }
        }
    }

    private fun openUrl(url: String, say: String? = null): Plan {
        if (!canStartScreens()) return Plan.Say(NEEDS_OVERLAY)
        val full = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        val uri = Uri.parse(full)
        val host = uri.host.orEmpty()
        if (uri.scheme !in listOf("http", "https") || !host.matches(Regex("[A-Za-z0-9.-]+"))) return Plan.Say("That doesn't look like a web address.")
        return if (start(Intent(Intent.ACTION_VIEW, uri))) Plan.Say(say ?: "Opening $host.") else Plan.Say("I couldn't open a browser.")
    }

    // --- calls and texts ---

    private fun call(name: String): Plan {
        if (name.count { it.isDigit() } >= 3) return Plan.Say("I only call people saved in your contacts.")
        if (!has(Manifest.permission.READ_CONTACTS) || !has(Manifest.permission.CALL_PHONE)) {
            return Plan.Say("I need permission to read contacts and make calls. Allow it in the wake word settings.")
        }
        val contact = when (val r = pickContact(name)) {
            is Picked.Fail -> return Plan.Say(r.say)
            is Picked.Ok -> r.contact
        }
        return Plan.Confirm("Call ${contact.name}? Say yes to confirm.") {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            try {
                telecom.placeCall(Uri.fromParts("tel", contact.number, null), Bundle())
                "Calling ${contact.name}."
            } catch (e: SecurityException) {
                "Android won't let me place the call."
            }
        }
    }

    private fun text(name: String, body: String): Plan {
        if (!has(Manifest.permission.READ_CONTACTS) || !has(Manifest.permission.SEND_SMS)) {
            return Plan.Say("I need permission to read contacts and send texts. Allow it in the wake word settings.")
        }
        if (body.length > MAX_TEXT) return Plan.Say("That message is too long to send by voice.")
        val contact = when (val r = pickContact(name)) {
            is Picked.Fail -> return Plan.Say(r.say)
            is Picked.Ok -> r.contact
        }
        return Plan.Confirm("Text ${contact.name}: $body. Say yes to send.") {
            val sms = smsManager()
            sms.sendMultipartTextMessage(contact.number, null, sms.divideMessage(body), null, null)
            "Sent."
        }
    }

    private class Contact(val name: String, val number: String)

    private sealed interface Picked {
        class Ok(val contact: Contact) : Picked
        class Fail(val say: String) : Picked
    }

    private fun pickContact(query: String): Picked {
        val contacts = contacts()
        return when (val r = NameMatcher.find(query, contacts.map { it.name })) {
            Result.None -> Picked.Fail("I couldn't find $query in your contacts.")
            is Result.Many -> Picked.Fail("I found several: ${r.indexes.take(3).joinToString(", ") { contacts[it].name }}. Say the full name.")
            is Result.One -> Picked.Ok(contacts[r.index])
        }
    }

    /** One entry per saved person, using their mobile number when they have several. */
    private fun contacts(): List<Contact> {
        val byName = LinkedHashMap<String, Pair<String, Boolean>>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
        )
        context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0)?.trim().orEmpty()
                val number = c.getString(1)?.trim().orEmpty()
                if (name.isEmpty() || number.isEmpty()) continue
                val mobile = c.getInt(2) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                val have = byName[name]
                if (have == null || (mobile && !have.second)) byName[name] = number to mobile
            }
        }
        return byName.map { Contact(it.key, it.value.first) }
    }

    @Suppress("DEPRECATION")
    private fun smsManager(): SmsManager =
        if (android.os.Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else SmsManager.getDefault()

    // --- quick controls ---

    private fun flashlight(on: Boolean): Plan {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            val ch = cm.getCameraCharacteristics(it)
            ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: return Plan.Say("This phone has no flashlight.")
        cm.setTorchMode(id, on)
        return Plan.Say(if (on) "Flashlight on." else "Flashlight off.")
    }

    private fun timer(seconds: Int): Plan {
        if (!canStartScreens()) return Plan.Say(NEEDS_OVERLAY)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (start(intent)) Plan.Say("Timer set for ${spoken(seconds)}.") else Plan.Say("I couldn't find a clock app.")
    }

    private fun alarm(hour: Int, minute: Int): Plan {
        if (!canStartScreens()) return Plan.Say(NEEDS_OVERLAY)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val at = "%d:%02d %s".format(if (hour % 12 == 0) 12 else hour % 12, minute, if (hour < 12) "AM" else "PM")
        return if (start(intent)) Plan.Say("Alarm set for $at.") else Plan.Say("I couldn't find a clock app.")
    }

    private fun volume(up: Boolean): Plan {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        repeat(2) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }
        return Plan.Say(if (up) "Volume up." else "Volume down.")
    }

    private fun media(action: MediaAction): Plan {
        val key = when (action) {
            MediaAction.Play -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.Pause -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        return Plan.Say("OK.")
    }

    // --- helpers ---

    private fun has(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Android 10+ stops a background service opening screens unless the person allowed "display over other apps". */
    private fun canStartScreens() = Settings.canDrawOverlays(context)

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }

    private fun spoken(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return listOfNotNull(
            if (h > 0) "$h hour${if (h > 1) "s" else ""}" else null,
            if (m > 0) "$m minute${if (m > 1) "s" else ""}" else null,
            if (s > 0) "$s second${if (s > 1) "s" else ""}" else null,
        ).joinToString(" ")
    }

    private companion object {
        const val MAX_TEXT = 300
        const val NEEDS_OVERLAY = "I need permission to display over other apps. Allow it in the wake word settings."
    }
}
