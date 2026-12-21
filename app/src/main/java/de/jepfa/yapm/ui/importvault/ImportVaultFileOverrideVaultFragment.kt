package de.jepfa.yapm.ui.importvault

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ExpandableListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import com.google.gson.JsonObject
import de.jepfa.yapm.R
import de.jepfa.yapm.model.encrypted.EncCredential
import de.jepfa.yapm.model.encrypted.EncLabel
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.model.secret.SecretKeyHolder
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.io.VaultExportService
import de.jepfa.yapm.service.label.LabelService
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.ui.BaseFragment
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.ui.UseCaseBackgroundLauncher
import de.jepfa.yapm.ui.importvault.ImportVaultFileOverrideVaultNamedAdapter.ChildType
import de.jepfa.yapm.ui.importvault.ImportVaultFileOverrideVaultNamedAdapter.GroupType
import de.jepfa.yapm.usecase.vault.ImportVaultUseCase
import de.jepfa.yapm.util.formatAsDateTime
import de.jepfa.yapm.util.toastText

class ImportVaultFileOverrideVaultFragment : BaseFragment() {

    init {
        enableBack = true
        backToPreviousFragment = true
    }

    private val adapters = HashMap<GroupType, ImportVaultFileOverrideVaultNamedAdapter>()
    private val expandableViews = HashMap<GroupType, ExpandableListView>()

    override fun onCreateView(
            inflater: LayoutInflater, container: ViewGroup?,
            savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_import_vault_file_override_vault, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, null)
        setTitle(R.string.import_vault_import_file_fragment_label)

        val importVaultActivity = getImportVaultActivity()
        val loadedFileStatusTextView = view.findViewById<TextView>(R.id.loaded_file_status)

        val jsonContent = getImportVaultActivity().parsedVault?.content ?: return

        val createdAt = jsonContent.get(VaultExportService.JSON_CREATION_DATE)?.asString
        val credentialsCount = jsonContent.get(VaultExportService.JSON_CREDENTIALS_COUNT)?.asString ?: 0
        val labelsCount = jsonContent.get(VaultExportService.JSON_LABELS_COUNT)?.asString ?: 0

        loadedFileStatusTextView.text = getString(R.string.vault_export_info2,
            formatAsDateTime(createdAt, importVaultActivity), credentialsCount, labelsCount)

        var credentialsToInsert: Set<ChildType>? = null
        var credentialsToUpdate: Set<ChildType>? = null
        var labelsToInsert: Set<ChildType>? = null
        var labelsToUpdate: Set<ChildType>? = null

        LabelService.externalHolder.clearAll()

            importVaultActivity.credentialViewModel.allCredentials.observe(importVaultActivity) { existingCredentials ->

            val existingCredentialIds =
                existingCredentials.mapNotNull { it.id }.toSet()

            val existingCredentialUids =
                existingCredentials.mapNotNull { it.uid }.toSet()

            val credentialsJson =
                jsonContent.get(VaultExportService.JSON_CREDENTIALS)?.asJsonArray ?: emptyList()

            val externalCredentials = credentialsJson
                .map { json -> EncCredential.fromJson(json) }
                .filterNotNull()

            val credentialsToBeInserted = externalCredentials
                .filterNot { existingCredentialIds.contains(it.id) }
                .filterNot { existingCredentialUids.contains(it.uid) }
                .map { ChildType(it.id!!, null, it) }

            val credentialsToBeUpdated = externalCredentials
                .filter {
                    (existingCredentialIds.contains(it.id)
                            || existingCredentialUids.contains(it.uid))
                        && !existingCredentials.contains(it) // Note:this compares the whole data of a credential
                }
                .filterNot { isContentEqualTo(importVaultActivity.masterSecretKey, it, existingCredentials) }
                .map { c -> ChildType(c.id!!, existingCredentials.find { it.id == c.id }, c) }

            credentialsToInsert = createExpandableView(
                credentialsToBeInserted,
                GroupType.CREDENTIALS_TO_BE_INSERTED,
                view,
                R.id.expandable_list_insert_credentials,
                R.id.button_select_none_all_insert_credentials,
                importVaultActivity,
                savedInstanceState
            )

            credentialsToUpdate = createExpandableView(
                credentialsToBeUpdated,
                GroupType.CREDENTIALS_TO_BE_UPDATED,
                view,
                R.id.expandable_list_update_credentials,
                R.id.button_select_none_all_update_credentials,
                importVaultActivity,
                savedInstanceState
            )
        }


        importVaultActivity.labelViewModel.allLabels.observe(importVaultActivity) { existingLabels ->

            val existingLabelIds =
                existingLabels.mapNotNull { it.id }.toSet()
            val existingLabelUids =
                existingLabels.mapNotNull { it.uid }.toSet()

            val labelsJson =
                jsonContent.get(VaultExportService.JSON_LABELS)?.asJsonArray ?: emptyList()

            val externalLabels = labelsJson
                .map { json -> EncLabel.fromJson(json) }
                .filterNotNull()

            importVaultActivity.masterSecretKey?.let {
                LabelService.externalHolder.initLabels(it, externalLabels.toSet())
            }

            val labelsToBeInserted = externalLabels
                .filterNot { existingLabelIds.contains(it.id) }
                .filterNot { existingLabelUids.contains(it.uid) }
                .map { ChildType(it.id!!, null, it) }

            val labelsToBeUpdated = externalLabels
                .filter {
                    (existingLabelIds.contains(it.id)
                            || existingLabelUids.contains(it.uid))
                        && !existingLabels.contains(it) // Note:this compares the whole data of a label
                }
                .filterNot { isContentEqualTo(importVaultActivity.masterSecretKey, it) }
                .map { l -> ChildType(l.id!!, existingLabels.find { it.id == l.id }, l) }

            labelsToInsert = createExpandableView(
                labelsToBeInserted,
                GroupType.LABELS_TO_BE_INSERTED,
                view,
                R.id.expandable_list_insert_labels,
                R.id.button_select_none_all_insert_labels,
                importVaultActivity,
                savedInstanceState
            )

            labelsToUpdate = createExpandableView(
                labelsToBeUpdated,
                GroupType.LABELS_TO_BE_UPDATED,
                view,
                R.id.expandable_list_update_labels,
                R.id.button_select_none_all_update_labels,
                importVaultActivity,
                savedInstanceState
            )
        }


        val copyOrigSwitch = view.findViewById<SwitchCompat>(R.id.switch_copy_orig)
        val importButton = view.findViewById<Button>(R.id.button_import_loaded_vault)

        importButton.setOnClickListener {

            val importVaultActivity: ImportVaultActivity? = getBaseActivityAs()

            val credentialsToOverride = HashSet<ChildType>()
            credentialsToInsert?.let {
                credentialsToOverride.addAll(it)
            }
            credentialsToUpdate?.let {
                credentialsToOverride.addAll(it)
            }

            val labelsToOverride = HashSet<ChildType>()
            labelsToInsert?.let {
                labelsToOverride.addAll(it)
            }
            labelsToUpdate?.let {
                labelsToOverride.addAll(it)
            }

            if (credentialsToOverride.isEmpty() && labelsToOverride.isEmpty()) {
                toastText(importVaultActivity, R.string.nothing_to_import)
                return@setOnClickListener
            }

            importVaultActivity?.let{ activity ->
                AlertDialog.Builder(activity)
                    .setTitle(R.string.import_vault_as_file)
                    .setMessage(activity.getString(R.string.message_import_vault_records, credentialsToOverride.size, labelsToOverride.size))
                    .setIcon(android.R.drawable.ic_dialog_alert)
                    .setPositiveButton(android.R.string.ok) { dialog, whichButton ->

                        PreferenceService
                            .getEncrypted(PreferenceService.DATA_ENCRYPTED_MASTER_KEY, activity)
                            ?.let { encMasterKey ->
                                importVault(
                                    jsonContent,
                                    encMasterKey,
                                    credentialsToOverride.map { it.id }.toSet(),
                                    labelsToOverride.map { it.id }.toSet(),
                                    copyOrigSwitch.isChecked,
                                    activity)
                            }

                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()

            }

        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        adapters.forEach { (k, v) ->
            outState.putIntArray(k.toString(), v.checkedChildren.map { it.id }.toIntArray())
        }
        expandableViews.forEach { (k, v) ->
            outState.putBoolean(k.toString() + "_view", v.isGroupExpanded(0))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        LabelService.externalHolder.clearAll()
    }

    private fun isContentEqualTo(
        masterSecretKey: SecretKeyHolder?,
        externalCredential: EncCredential,
        existingCredentials: List<EncCredential>): Boolean {
        if (masterSecretKey == null) {
            return false
        }

        val existingCredential = existingCredentials.find { it.id == externalCredential.id }
            ?: return false

        return collectCredentialDifferenceResIds(masterSecretKey, existingCredential, externalCredential).isEmpty()
    }

    private fun isContentEqualTo(
        masterSecretKey: SecretKeyHolder?,
        externalLabel: EncLabel): Boolean {
        if (masterSecretKey == null) {
            return false
        }

        val existingLabel = LabelService.defaultHolder.lookupByLabelId(externalLabel.id!!) ?: return false

        return collectLabelDifferenceResIds(masterSecretKey, existingLabel, externalLabel).isEmpty()
    }

    companion object {
        private inline fun addPresenceDiff(
            diffs: MutableList<Int>,
            existingPresent: Boolean,
            externalPresent: Boolean,
            isEqual: () -> Boolean,
            diffResId: Int,
            missingResId: Int,
            erasedResId: Int,
        ) {
            if (!existingPresent && !externalPresent) {
                return
            }
            when {
                !existingPresent && externalPresent -> diffs.add(missingResId)
                existingPresent && !externalPresent -> diffs.add(erasedResId)
                !isEqual() -> diffs.add(diffResId)
            }
        }

        internal fun collectCredentialDifferenceResIds(
            masterSecretKey: SecretKeyHolder,
            existingCredential: EncCredential,
            externalCredential: EncCredential
        ): List<Int> {
            val diffs = mutableListOf<Int>()

            val externalName = SecretService.decryptCommonString(masterSecretKey, externalCredential.name)
            val existingName = SecretService.decryptCommonString(masterSecretKey, existingCredential.name)
            addPresenceDiff(
                diffs,
                existingName.isNotEmpty(),
                externalName.isNotEmpty(),
                { externalName == existingName },
                R.string.diff_name,
                R.string.diff_name_missing,
                R.string.diff_name_erased,
            )

            val externalUser = SecretService.decryptCommonString(masterSecretKey, externalCredential.user)
            val existingUser = SecretService.decryptCommonString(masterSecretKey, existingCredential.user)
            addPresenceDiff(
                diffs,
                existingUser.isNotEmpty(),
                externalUser.isNotEmpty(),
                { externalUser == existingUser },
                R.string.diff_username,
                R.string.diff_username_missing,
                R.string.diff_username_erased,
            )

            val externalPasswd = SecretService.decryptPassword(masterSecretKey, externalCredential.passwordData.password)
            val existingPasswd = SecretService.decryptPassword(masterSecretKey, existingCredential.passwordData.password)
            try {
                addPresenceDiff(
                    diffs,
                    !existingPasswd.isEmpty(),
                    !externalPasswd.isEmpty(),
                    { externalPasswd.isEqual(existingPasswd) },
                    R.string.diff_password,
                    R.string.diff_password_missing,
                    R.string.diff_password_erased,
                )
            } finally {
                externalPasswd.clear()
                existingPasswd.clear()
            }

            if (externalCredential.passwordData.isObfuscated != existingCredential.passwordData.isObfuscated) {
                diffs.add(R.string.diff_password_obfuscation)
            }

            val externalWebsite = SecretService.decryptCommonString(masterSecretKey, externalCredential.website)
            val existingWebsite = SecretService.decryptCommonString(masterSecretKey, existingCredential.website)
            addPresenceDiff(
                diffs,
                existingWebsite.isNotEmpty(),
                externalWebsite.isNotEmpty(),
                { externalWebsite == existingWebsite },
                R.string.diff_website,
                R.string.diff_website_missing,
                R.string.diff_website_erased,
            )

            val externalAdditionalInfo =
                SecretService.decryptCommonString(masterSecretKey, externalCredential.additionalInfo)
            val existingAdditionalInfo =
                SecretService.decryptCommonString(masterSecretKey, existingCredential.additionalInfo)
            addPresenceDiff(
                diffs,
                existingAdditionalInfo.isNotEmpty(),
                externalAdditionalInfo.isNotEmpty(),
                { externalAdditionalInfo == existingAdditionalInfo },
                R.string.diff_additional_info,
                R.string.diff_additional_info_missing,
                R.string.diff_additional_info_erased,
            )

            val externalLabelIds =
                LabelService.externalHolder.decryptLabelsIdsForCredential(masterSecretKey, externalCredential)
            val existingLabelIds =
                LabelService.defaultHolder.decryptLabelsIdsForCredential(masterSecretKey, existingCredential)
            addPresenceDiff(
                diffs,
                existingLabelIds.isNotEmpty(),
                externalLabelIds.isNotEmpty(),
                { externalLabelIds == existingLabelIds },
                R.string.diff_labels,
                R.string.diff_labels_missing,
                R.string.diff_labels_erased,
            )

            val externalExpiresAt = SecretService.decryptLong(masterSecretKey, externalCredential.timeData.expiresAt)
            val existingExpiresAt = SecretService.decryptLong(masterSecretKey, existingCredential.timeData.expiresAt)
            addPresenceDiff(
                diffs,
                existingExpiresAt != null && existingExpiresAt > 0L,
                externalExpiresAt != null && externalExpiresAt > 0L,
                { externalExpiresAt == existingExpiresAt },
                R.string.diff_expiry_date,
                R.string.diff_expiry_date_missing,
                R.string.diff_expiry_date_erased,
            )

            if (externalCredential.pinned != existingCredential.pinned) {
                diffs.add(R.string.diff_marked_status)
            }

            val externalOtp = externalCredential.otpData?.encOtpAuthUri?.let {
                SecretService.decryptCommonString(masterSecretKey, it)
            }
            val existingOtp = existingCredential.otpData?.encOtpAuthUri?.let {
                SecretService.decryptCommonString(masterSecretKey, it)
            }
            addPresenceDiff(
                diffs,
                !existingOtp.isNullOrEmpty(),
                !externalOtp.isNullOrEmpty(),
                { externalOtp == existingOtp },
                R.string.diff_otp_config,
                R.string.diff_otp_config_missing,
                R.string.diff_otp_config_erased,
            )

            val externalPasskey = externalCredential.passkeyData?.encPasskeyConfig?.let {
                SecretService.decryptCommonString(masterSecretKey, it)
            }
            val existingPasskey = existingCredential.passkeyData?.encPasskeyConfig?.let {
                SecretService.decryptCommonString(masterSecretKey, it)
            }
            addPresenceDiff(
                diffs,
                !existingPasskey.isNullOrEmpty(),
                !externalPasskey.isNullOrEmpty(),
                { externalPasskey == existingPasskey },
                R.string.diff_passkey_config,
                R.string.diff_passkey_config_missing,
                R.string.diff_passkey_config_erased,
            )

            return diffs
        }

        internal fun collectLabelDifferenceResIds(
            masterSecretKey: SecretKeyHolder,
            existingLabel: de.jepfa.yapm.ui.label.Label,
            externalLabel: EncLabel
        ): List<Int> {
            val diffs = mutableListOf<Int>()

            val externalName = SecretService.decryptCommonString(masterSecretKey, externalLabel.name)
            addPresenceDiff(
                diffs,
                existingLabel.name.isNotEmpty(),
                externalName.isNotEmpty(),
                { externalName == existingLabel.name },
                R.string.diff_name,
                R.string.diff_name_missing,
                R.string.diff_name_erased,
            )

            val externalDescription = SecretService.decryptCommonString(masterSecretKey, externalLabel.description)
            addPresenceDiff(
                diffs,
                existingLabel.description.isNotEmpty(),
                externalDescription.isNotEmpty(),
                { externalDescription == existingLabel.description },
                R.string.diff_description,
                R.string.diff_description_missing,
                R.string.diff_description_erased,
            )

            addPresenceDiff(
                diffs,
                existingLabel.colorRGB != null,
                externalLabel.color != null,
                { externalLabel.color == existingLabel.colorRGB },
                R.string.diff_color,
                R.string.diff_color_missing,
                R.string.diff_color_erased,
            )

            return diffs
        }
    }


    private fun createExpandableView(
        children: List<ChildType>,
        groupType: GroupType,
        view: View,
        expandableListViewId: Int,
        selectNoneAllCheckBoxId: Int,
        importVaultActivity: ImportVaultActivity,
        savedInstanceState: Bundle?
    ): Set<ChildType> {

        val expandableListView =
            view.findViewById<ExpandableListView>(expandableListViewId)
        expandableViews[groupType] = expandableListView

        val selectNoneAll =
            view.findViewById<CheckBox>(selectNoneAllCheckBoxId)

        val checkedChildren = fillChildrenFromState(groupType, children, savedInstanceState)
        val adapter = ImportVaultFileOverrideVaultNamedAdapter(
                selectNoneAll,
                importVaultActivity,
                groupType,
                children,
                checkedChildren
            )
        expandableListView.setAdapter(adapter)
        adapters[groupType] = adapter

        savedInstanceState?.getBoolean(groupType.toString() + "_view")?.let { expanded ->
            if (expanded) {
                expandableListView.expandGroup(0)
            }
        }

        selectNoneAll.setOnClickListener {
            adapter.selectNoneAllClicked()
        }

        return adapter.checkedChildren
    }

    private fun fillChildrenFromState(
        groupType: GroupType,
        children: List<ChildType>,
        savedInstanceState: Bundle?
    ): MutableSet<ChildType> {
        val ids = savedInstanceState?.getIntArray(groupType.toString())?.toList()
            ?: return children.toMutableSet()

        return ids.mapNotNull { id ->
            children.find { it.id == id }
        }.toMutableSet()
    }

    private fun getImportVaultActivity() : ImportVaultActivity {
        return getBaseActivity() as ImportVaultActivity
    }

    private fun importVault(
        jsonContent: JsonObject,
        encMasterKey: Encrypted,
        credentialIdsToOverride: Set<Int>,
        labelIdsToOverride: Set<Int>,
        copyOrigin: Boolean,
        activity: SecureActivity
    ) {
        UseCaseBackgroundLauncher(ImportVaultUseCase)
            .launch(activity, ImportVaultUseCase.Input(
                jsonContent,
                encMasterKey.toBase64String(),
                credentialIdsToOverride = credentialIdsToOverride,
                labelIdsToOverride = labelIdsToOverride,
                override = true,
                copyOrigin = copyOrigin)
            )
            { output ->
                if (!output.success) {
                    toastText(context, R.string.something_went_wrong)
                }
                else {
                    getBaseActivity()?.finish()
                }
            }
    }

}