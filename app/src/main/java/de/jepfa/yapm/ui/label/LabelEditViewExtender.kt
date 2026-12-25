
package de.jepfa.yapm.ui.label

import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AutoCompleteTextView
import android.widget.ImageView
import androidx.core.view.iterator
import androidx.core.view.size
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import de.jepfa.yapm.R
import de.jepfa.yapm.model.encrypted.EncLabel
import de.jepfa.yapm.service.label.LabelService
import de.jepfa.yapm.service.secret.SecretService.encryptCommonString
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.util.Constants
import de.jepfa.yapm.util.createAndAddLabelChip
import de.jepfa.yapm.util.toastText
import kotlin.random.Random


class LabelEditViewExtender(
    private val activity: SecureActivity,
    view: View,
    lifecycleOwner: LifecycleOwner = activity,
) {

    private val LAST_CHARS = listOf(' ', '\t', System.lineSeparator())


    private var allLabelAdapter = LabelListAdapter(activity, ArrayList(LabelService.defaultHolder.getAllLabels()))

    private var editCredentialLabelsTextView: AutoCompleteTextView = view.findViewById(R.id.autocomplete_labels_textview)
    private var editCredentialLabelsChipGroup: ChipGroup = view.findViewById(R.id.autocomplete_labels_chipgroup)

    init {

        editCredentialLabelsTextView.setAdapter(allLabelAdapter)

        ensureLabelsLoadedFromViewModel()

        activity.labelViewModel.allLabels.observe(lifecycleOwner) { labels ->
            activity.masterSecretKey?.let { key ->
                LabelService.defaultHolder.initLabels(key, labels.toSet())
                refreshAvailableLabels()
            }
        }

        editCredentialLabelsTextView.setOnItemClickListener { parent, _, position, _ ->
            editCredentialLabelsTextView.text = null
            val selectedLabel = parent.getItemAtPosition(position) as Label
            addLabelToLabelGroup(selectedLabel)
        }

        editCredentialLabelsTextView.setOnClickListener {
            if (editCredentialLabelsTextView.text.isNullOrBlank()) {
                showAvailableLabelsDropDown(toastIfEmpty = false)
            }
        }

        view.findViewById<ImageView>(R.id.autocomplete_label_icon)?.setOnClickListener {
            showAvailableLabelsDropDown(toastIfEmpty = true)
        }

        editCredentialLabelsTextView.setOnFocusChangeListener { v, hasFocus ->
            if(!hasFocus){
                val unfinishedText = editCredentialLabelsTextView.text.toString()
                addTextToLabelGroup(unfinishedText, silent = false)
                editCredentialLabelsTextView.text = null
                editCredentialLabelsTextView.dismissDropDown()
            }
        }

        editCredentialLabelsTextView.setOnEditorActionListener { v, actionId, event ->
            if(actionId == EditorInfo.IME_ACTION_DONE){
                val unfinishedText = editCredentialLabelsTextView.text.toString()
                addTextToLabelGroup(unfinishedText, silent = false)
                editCredentialLabelsTextView.text = null
                editCredentialLabelsTextView.dismissDropDown()

                true
            }
            else {
                false
            }
        }

        editCredentialLabelsTextView.doAfterTextChanged {
            val committedText = it.toString()
            if (isCommittedLabelName(committedText)) {
                val labelName = clearCommittedLabelName(committedText)
                addTextToLabelGroup(labelName, silent = false)
                editCredentialLabelsTextView.text = null
                editCredentialLabelsTextView.dismissDropDown()

            }
        }

    }

    fun commitStaleInput() {
        val unfinishedText = editCredentialLabelsTextView.text.toString()
        addTextToLabelGroup(unfinishedText, silent = true)
        editCredentialLabelsTextView.text = null
        editCredentialLabelsTextView.dismissDropDown()

    }

    fun addPersistedLabels(labels: List<Label>) {
        labels
            .forEach { label ->
                if (!containsLabel(editCredentialLabelsChipGroup, label)) {
                    createAndAddChip(label, editCredentialLabelsChipGroup)
                }
            }
    }

    fun refreshAvailableLabels(showDropDownIfFocused: Boolean = true) {
        val selectedNames = getCommittedLabelNames().toSet()
        val availableLabels = LabelService.defaultHolder.getAllLabels()
            .filterNot { selectedNames.contains(it.name) }
        allLabelAdapter.updateLabels(availableLabels)
        if (showDropDownIfFocused && (editCredentialLabelsTextView.hasFocus() || editCredentialLabelsTextView.isPopupShowing)) {
            allLabelAdapter.filter.filter(editCredentialLabelsTextView.text) { count ->
                if (count > 0 && (editCredentialLabelsTextView.hasFocus() || editCredentialLabelsTextView.isPopupShowing)) {
                    editCredentialLabelsTextView.post {
                        if (editCredentialLabelsTextView.isAttachedToWindow && editCredentialLabelsTextView.hasFocus()) {
                            editCredentialLabelsTextView.showDropDown()
                        }
                    }
                }
            }
        }
    }

    private fun ensureLabelsLoadedFromViewModel() {
        if (LabelService.defaultHolder.isEmpty()) {
            activity.masterSecretKey?.let { key ->
                activity.labelViewModel.allLabels.value?.let { labels ->
                    LabelService.defaultHolder.initLabels(key, labels.toSet())
                    refreshAvailableLabels(showDropDownIfFocused = false)
                }
            }
        }
    }

    private fun showAvailableLabelsDropDown(toastIfEmpty: Boolean) {
        ensureLabelsLoadedFromViewModel()
        if (LabelService.defaultHolder.isEmpty()) {
            if (toastIfEmpty) {
                toastText(activity, R.string.start_typing_to_filter_labels)
            }
            return
        }
        refreshAvailableLabels(showDropDownIfFocused = false)
        editCredentialLabelsTextView.requestFocus()
        allLabelAdapter.filter.filter(editCredentialLabelsTextView.text) { count ->
            if (count > 0) {
                editCredentialLabelsTextView.post {
                    if (editCredentialLabelsTextView.isAttachedToWindow) {
                        editCredentialLabelsTextView.showDropDown()
                    }
                }
            }
        }
    }

    fun getCommittedLabelNames(): List<String> {
        return mapToLabelName(editCredentialLabelsChipGroup)
    }

    private fun mapToLabelName(chipGroup: ChipGroup): List<String> {
        val chipNames = ArrayList<String>(chipGroup.size)
        chipGroup.iterator().forEach {
            val chip = it as Chip
            chipNames.add(chip.text.toString())
        }
        return chipNames.toList()
    }

    private fun addTextToLabelGroup(labelName: String, silent: Boolean) {
        if (labelName.isNotBlank()) {
            val label = LabelService.defaultHolder.lookupByLabelName(labelName) ?: LabelService.defaultHolder.createNewLabel(labelName, activity)
            val maxLabelLength = activity.resources.getInteger(R.integer.max_label_name_length)
            val chipsCount = editCredentialLabelsChipGroup.size
            if (containsLabel(editCredentialLabelsChipGroup, label)) {
                if (silent) return;
                toastText(
                    activity,
                    R.string.label_already_in_ist)
            }
            else if (chipsCount >= Constants.MAX_LABELS_PER_CREDENTIAL) {
                if (silent) return;
                toastText(
                    activity,
                    activity.getString(R.string.max_labels_reached, Constants.MAX_LABELS_PER_CREDENTIAL)
                )
            } else if (label.name.length > maxLabelLength) {
                if (silent) return;
                toastText(
                    activity,
                    activity.getString(R.string.label_too_long, maxLabelLength)
                )
            } else {
                createAndAddChip(label, editCredentialLabelsChipGroup)

                // save label
                saveLabelIfNeeded(label)
            }
        }
    }


    private fun saveLabelIfNeeded(label: Label) {
        activity.masterSecretKey?.let { key ->
            val existing = LabelService.defaultHolder.lookupByLabelName(label.name)
            if (existing == null) {
                val encName = encryptCommonString(key, label.name)
                val encDesc = encryptCommonString(key, label.description)
                val encLabel = EncLabel(null, null, encName, encDesc, label.colorRGB)
                activity.labelViewModel.insert(encLabel, activity)
            }
        }
    }

    private fun addLabelToLabelGroup(label: Label) {
        val chipsCount = editCredentialLabelsChipGroup.size
        if (containsLabel(editCredentialLabelsChipGroup, label)) {
            toastText(
                activity,
                R.string.label_already_in_ist)
        }
        else if (chipsCount >= Constants.MAX_LABELS_PER_CREDENTIAL) {
            toastText(
                activity,
                activity.getString(R.string.max_labels_reached, Constants.MAX_LABELS_PER_CREDENTIAL)
            )
        } else {
            createAndAddChip(label, editCredentialLabelsChipGroup)

            // save label
            saveLabelIfNeeded(label)
        }
    }

    private fun containsLabel(chipGroup: ChipGroup, label: Label): Boolean {
        for (child in chipGroup) {
            if (child is Chip) {
                if (child.text == label.name) {
                    return true
                }
            }
        }
        return false
    }

    private fun createAndAddChip(
        label: Label,
        chipGroup: ChipGroup,
    ): Chip {
        val chip = createAndAddLabelChip(label, chipGroup, thinner = false, activity)
        allLabelAdapter.remove(label)

        chip.isCloseIconVisible = true
        chip.setOnCloseIconClickListener {
            chipGroup.removeView(chip)
            allLabelAdapter.add(label)
        }
        return chip
    }

    private fun isCommittedLabelName(text: String): Boolean {
        if (text.isBlank()) {
            return false
        }

        val lastChar = text.last()
        return lastChar in LAST_CHARS
    }

    private fun clearCommittedLabelName(text: String): String {
        if (text.isEmpty()) {
            return text
        }
        return text.substring(0, text.length - 1)
    }


}