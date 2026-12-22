package de.jepfa.yapm.ui.intro

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import androidx.fragment.app.Fragment
import de.jepfa.yapm.R
import de.jepfa.yapm.service.PreferenceService

class WhatsNew3_0Fragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_whats_new_in_3_0, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val enableLengthSlider = view.findViewById<CheckBox>(R.id.enable_length_slider)
        val promptText = getString(R.string.whats_new_in_3_0_enable_length_slider)
        val enabledText = getString(R.string.whats_new_in_3_0_enabled_length_slider)

        val currentState = PreferenceService.getAsBool(
            PreferenceService.PREF_USE_PASSWD_LENGTH_SLIDER,
            false,
            context
        )
        enableLengthSlider.isChecked = currentState
        enableLengthSlider.text = if (currentState) enabledText else promptText

        enableLengthSlider.setOnCheckedChangeListener { _, checked ->
            PreferenceService.putBoolean(
                PreferenceService.PREF_USE_PASSWD_LENGTH_SLIDER,
                checked,
                context
            )
            enableLengthSlider.text = if (checked) enabledText else promptText
        }
    }
}
