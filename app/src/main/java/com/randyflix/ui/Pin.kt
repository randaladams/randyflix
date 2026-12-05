package com.randyflix.ui

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.randyflix.Settings

/** The 4-digit PIN that deleting needs (Settings → Deleting). */
object Pin {
    /** Asks for 4 digits and passes them to [done] (nothing happens on Cancel or a short entry). */
    fun ask(activity: Activity, title: String, done: (String) -> Unit) {
        val field = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(4))
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            hint = "4 digits"
        }
        val pad = Format.dp(activity, 20)
        val box = LinearLayout(activity).apply { setPadding(pad, pad / 2, pad, 0); addView(field) }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val pin = field.text.toString()
                if (pin.length == 4 && pin.all { it.isDigit() }) done(pin)
                else Toast.makeText(activity, "The PIN is 4 digits", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .create()
        field.setOnEditorActionListener { _, _, _ ->
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()
            true
        }
        dialog.show()
        field.requestFocus()
    }

    /** Asks for the PIN and runs [ok] only if it's right. */
    fun check(activity: Activity, title: String = "PIN", ok: () -> Unit) {
        ask(activity, title) { pin ->
            if (Settings.deletePinMatches(pin)) ok()
            else Toast.makeText(activity, "Wrong PIN", Toast.LENGTH_SHORT).show()
        }
    }
}
