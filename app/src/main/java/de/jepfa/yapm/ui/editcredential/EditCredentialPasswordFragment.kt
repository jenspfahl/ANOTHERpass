package de.jepfa.yapm.ui.editcredential

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputFilter.LengthFilter
import android.text.InputType
import android.view.*
import android.widget.*
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.updatePadding
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayout.OnTabSelectedListener
import de.jepfa.yapm.R
import de.jepfa.yapm.model.encrypted.EncCredential
import de.jepfa.yapm.model.encrypted.EncCredential.Companion.EXTRA_CREDENTIAL_OTP_DATA
import de.jepfa.yapm.model.encrypted.EncCredential.Companion.EXTRA_CREDENTIAL_PASSKEY_DATA
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.model.encrypted.OtpData
import de.jepfa.yapm.model.encrypted.PasskeyData
import de.jepfa.yapm.model.passkey.PasskeyConfig
import de.jepfa.yapm.model.secret.Key
import de.jepfa.yapm.model.secret.Password
import de.jepfa.yapm.model.secret.SecretKeyHolder
import de.jepfa.yapm.model.session.Session
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.PreferenceService.PREF_USE_EXTENDED_SPECIAL_CHARS
import de.jepfa.yapm.service.credentialprovider.PasskeyService
import de.jepfa.yapm.service.label.LabelService
import de.jepfa.yapm.service.nfc.NfcService
import de.jepfa.yapm.service.overlay.DetachHelper
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.service.secretgenerator.GeneratorBase.Companion.DEFAULT_OBFUSCATIONABLE_SPECIAL_CHARS
import de.jepfa.yapm.service.secretgenerator.SecretStrength
import de.jepfa.yapm.service.secretgenerator.passphrase.PassphraseGenerator
import de.jepfa.yapm.service.secretgenerator.passphrase.PassphraseGeneratorSpec
import de.jepfa.yapm.service.secretgenerator.password.PasswordGenerator
import de.jepfa.yapm.service.secretgenerator.password.PasswordGeneratorSpec
import de.jepfa.yapm.service.secretgenerator.pin.PinGenerator
import de.jepfa.yapm.service.secretgenerator.pin.PinGeneratorSpec
import de.jepfa.yapm.ui.SecureFragment
import de.jepfa.yapm.ui.credential.ConfigOtpActivity
import de.jepfa.yapm.ui.credential.DeobfuscationDialog
import de.jepfa.yapm.ui.nfc.NfcActivity
import de.jepfa.yapm.ui.passkey.ConfigPasskeyActivity
import de.jepfa.yapm.usecase.credential.ShowPasswordStrengthUseCase
import de.jepfa.yapm.usecase.vault.LockVaultUseCase
import de.jepfa.yapm.util.ClipboardUtil
import de.jepfa.yapm.util.Constants
import de.jepfa.yapm.util.DebugInfo
import de.jepfa.yapm.util.FileUtil
import de.jepfa.yapm.util.PasswordColorizer
import de.jepfa.yapm.util.PermissionChecker
import de.jepfa.yapm.util.QRCodeUtil
import de.jepfa.yapm.util.getEncryptedExtra
import de.jepfa.yapm.util.toastText
import kotlin.math.max


private const val DEFAULT_PIN_LENGTH = 6

class EditCredentialPasswordFragment : SecureFragment() {

    private var importCxfFileLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result: ActivityResult ->
        if (result.resultCode == Activity.RESULT_OK) {
            val selectedFile = result.data?.data ?: return@registerForActivityResult
            val activity = getBaseActivity() ?: return@registerForActivityResult
            try {
                val content = FileUtil.readFile(activity, selectedFile)
                if (content != null) {
                    importCxfPasskey(content)
                }
                else {
                    toastText(activity, R.string.passkey_cannot_import_cxf)
                }
            }
            catch (e: Exception) {
                DebugInfo.logException("PASSKEY", "cannot import CXF file $selectedFile", e)
                toastText(activity, R.string.passkey_cannot_import_cxf)
            }
        }
    }

    private var startForResult = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result: ActivityResult ->
        if (result.resultCode == Activity.RESULT_OK) {
            val encOtpData = result.data?.getEncryptedExtra(EXTRA_CREDENTIAL_OTP_DATA)
            if (encOtpData != null) {
                if (encOtpData.isEmpty()) {
                    currentCredential.otpData = null
                }
                else {
                    currentCredential.otpData = OtpData(encOtpData)
                }
            }
            val encPasskeyData = result.data?.getEncryptedExtra(EXTRA_CREDENTIAL_PASSKEY_DATA)
            if (encPasskeyData != null) {
                if (encPasskeyData.isEmpty()) {
                    currentCredential.passkeyData = null
                }
                else {
                    currentCredential.passkeyData = PasskeyData(encPasskeyData)
                }
                editCredentialActivity.invalidateOptionsMenu()
            }
        }
    }

    private val PASSPHRASE_STRENGTH_DEFAULT = SecretStrength.ULTRA
    private val PASSWORD_STRENGTH_DEFAULT = SecretStrength.STRONG

    private lateinit var currentCredential: EncCredential
    private lateinit var editCredentialActivity: EditCredentialActivity
    private lateinit var generatedPasswdView: TextView
    private lateinit var passParams: LinearLayout
    private lateinit var pinParams: LinearLayout
    private lateinit var pinNumberPicker: NumberPicker
    private lateinit var passwdTypeTab: TabLayout
    private lateinit var switchUpperCaseChar: SwitchCompat
    private lateinit var switchAddDigit: SwitchCompat
    private lateinit var switchAddSpecialChar: SwitchCompat
    private lateinit var radioStrengthsContainer: HorizontalScrollView
    private lateinit var radioStrength: RadioGroup
    private lateinit var sliderLengthContainer: LinearLayout
    private lateinit var lengthSlider: Slider
    private lateinit var sliderLengthMin: TextView
    private lateinit var sliderLengthValue: TextView
    private lateinit var sliderLengthMax: TextView

    private var useLengthSlider = false
    private var isSliderTracking = false
    private var selectedPassphraseLength = MIN_PASSPHRASE_LENGTH
    private var selectedPasswordLength = MIN_PASSWORD_LENGTH

    private var optionsMenu: Menu? = null

    private var generatedPassword: Password = Password.empty()

    private lateinit var passphraseGenerator: PassphraseGenerator
    private lateinit var passwordGenerator: PasswordGenerator
    private lateinit var pinGenerator: PinGenerator

    private var passwordPresentation = Password.FormattingStyle.DEFAULT
    private var multiLine = false

    private var passwordCombinations: Double? = null
    private var passwordCombinationsGuessed = false

    private var obfuscatePasswordRequired = false
    private var obfuscationKey: Key? = null

    init {
        enableBack = true
        backToPreviousFragment = true
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        passphraseGenerator = PassphraseGenerator(context = context)
        passwordGenerator = PasswordGenerator(context = context)
        pinGenerator = PinGenerator(context = context)
    }

    override fun onCreateView(
            inflater: LayoutInflater, container: ViewGroup?,
            savedInstanceState: Bundle?
    ): View? {
        if (Session.isDenied()) {
            getSecureActivity()?.let { LockVaultUseCase.execute(it) }
            return null
        }

        savedInstanceState?.getBoolean("obfuscatePasswordRequired")?.let {
            obfuscatePasswordRequired = it
        }


        editCredentialActivity = getBaseActivity() as EditCredentialActivity

        val formatted = PreferenceService.getAsBool(PreferenceService.PREF_PASSWD_SHOW_FORMATTED, context)
        multiLine = PreferenceService.getAsBool(PreferenceService.PREF_PASSWD_WORDS_ON_NL, context)
        passwordPresentation = Password.FormattingStyle.createFromFlags(multiLine, formatted)

        return inflater.inflate(R.layout.fragment_edit_credential_password, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, null)

        val editPasswdImageView: ImageView = view.findViewById(R.id.imageview_edit_passwd)
        val passwdStrengthImageView: ImageView = view.findViewById(R.id.imageview_passwd_strength)
        generatedPasswdView = view.findViewById(R.id.generated_passwd)
        radioStrengthsContainer = view.findViewById(R.id.radio_strengths_container)
        radioStrength = view.findViewById(R.id.radio_strengths)
        sliderLengthContainer = view.findViewById(R.id.slider_length_container)
        lengthSlider = view.findViewById(R.id.slider_passwd_length)
        sliderLengthMin = view.findViewById(R.id.slider_length_min)
        sliderLengthValue = view.findViewById(R.id.slider_length_value)
        sliderLengthMax = view.findViewById(R.id.slider_length_max)
        passwdTypeTab = view.findViewById(R.id.tab_passwd_type)
        passParams = view.findViewById(R.id.pass_params)
        pinParams = view.findViewById(R.id.pin_params)
        pinNumberPicker = view.findViewById(R.id.pin_number_picker)
        pinNumberPicker.minValue = 1
        pinNumberPicker.value = getPinLength()
        pinNumberPicker.maxValue = 50
        pinNumberPicker.wrapSelectorWheel = false
        pinNumberPicker.setOnValueChangedListener { _, _, newVal ->
            PreferenceService.putInt(PreferenceService.PREF_GENERATED_PIN_LENGTH, newVal, activity)
        }

        useLengthSlider = getPref(PreferenceService.PREF_USE_PASSWD_LENGTH_SLIDER)
        val defaultStrength = getStrengthEnum(
            PreferenceService.getAsString(PreferenceService.PREF_PASSWD_STRENGTH, getBaseActivity())
        )
        val savedPassphraseLength = PreferenceService.getAsInt(
            PreferenceService.PREF_GENERATED_PASSPHRASE_LENGTH,
            activity
        )
        selectedPassphraseLength = (if (savedPassphraseLength in MIN_PASSPHRASE_LENGTH..MAX_PASSPHRASE_LENGTH) {
            (savedPassphraseLength / PASSPHRASE_STEP) * PASSPHRASE_STEP
        } else {
            defaultStrength.pseudoPhraseLength
        }).coerceIn(MIN_PASSPHRASE_LENGTH, MAX_PASSPHRASE_LENGTH)

        val savedPasswordLength = PreferenceService.getAsInt(
            PreferenceService.PREF_GENERATED_PASSWD_LENGTH,
            activity
        )
        selectedPasswordLength = (if (savedPasswordLength in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH) {
            savedPasswordLength
        } else {
            defaultStrength.ordinaryPasswordLength
        }).coerceIn(MIN_PASSWORD_LENGTH, MAX_PASSWORD_LENGTH)

        if (useLengthSlider) {
            radioStrengthsContainer.visibility = View.GONE
            sliderLengthContainer.visibility = View.VISIBLE
            lengthSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    isSliderTracking = true
                }

                override fun onStopTrackingTouch(slider: Slider) {
                    isSliderTracking = false
                    persistLengthSliderState(slider.value.toInt())
                }
            })
            lengthSlider.addOnChangeListener { _, value, fromUser ->
                val intValue = value.toInt()
                if (fromUser) {
                    if (isPassphraseSelected()) {
                        selectedPassphraseLength = intValue
                    } else if (isPasswordSelected()) {
                        selectedPasswordLength = intValue
                    }
                    if (!isSliderTracking) {
                        persistLengthSliderState(intValue)
                    }
                }
                updateLengthSliderLabel(intValue)
            }
        } else {
            radioStrengthsContainer.visibility = View.VISIBLE
            sliderLengthContainer.visibility = View.GONE
        }

        passwdTypeTab.addOnTabSelectedListener(object: OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                if (tab?.position == 2) {
                    passParams.visibility = View.GONE
                    pinParams.visibility = View.VISIBLE
                    pinNumberPicker.value = getPinLength()
                }
                else {
                    passParams.visibility = View.VISIBLE
                    pinParams.visibility = View.GONE
                    if (useLengthSlider) {
                        configureLengthSliderForSelectedTab()
                    }
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {
            }

            override fun onTabReselected(tab: TabLayout.Tab?) {
            }
        })


        tweakTabWeight(0, 0.2f)
        tweakTabWeight(1, 0.2f)
        tweakTabWeight(2, 0.1f)

        val tab = getPreferedTab()
        if (tab != null) passwdTypeTab.selectTab(tab)
        if (useLengthSlider) {
            configureLengthSliderForSelectedTab()
        }

        //fill UI
        currentCredential = editCredentialActivity.current?: return

        masterSecretKey?.let{ key ->
            updatePasswordView(key, currentCredential)
        }
        updateObfuscationMenuItems(currentCredential)

        val radioStrengthNormal: RadioButton = view.findViewById(R.id.radio_strength_normal)
        val radioStrengthStrong: RadioButton = view.findViewById(R.id.radio_strength_strong)
        val radioStrengthSuperStrong: RadioButton = view.findViewById(R.id.radio_strength_super_strong)
        val radioStrengthExtreme: RadioButton = view.findViewById(R.id.radio_strength_extreme)
        val radioStrengthHyper: RadioButton = view.findViewById(R.id.radio_strength_hyper)

        buildRadioButton(radioStrengthNormal, SecretStrength.NORMAL)
        buildRadioButton(radioStrengthStrong, SecretStrength.STRONG)
        buildRadioButton(radioStrengthSuperStrong, SecretStrength.ULTRA)
        buildRadioButton(radioStrengthExtreme, SecretStrength.EXTREME)
        buildRadioButton(radioStrengthHyper, SecretStrength.HYPER)

        switchUpperCaseChar = view.findViewById(R.id.switch_upper_case_char)
        switchAddDigit = view.findViewById(R.id.switch_add_digit)
        switchAddSpecialChar = view.findViewById(R.id.switch_add_special_char)

        switchUpperCaseChar.isChecked = getPref(PreferenceService.PREF_WITH_UPPER_CASE)
        switchAddDigit.isChecked = getPref(PreferenceService.PREF_WITH_DIGITS)
        switchAddSpecialChar.isChecked = getPref(PreferenceService.PREF_WITH_SPECIAL_CHARS)

        val buttonGeneratePasswd: Button = view.findViewById(R.id.button_generate_passwd)
        buttonGeneratePasswd.setOnClickListener {
            val password = generatePassword()
            currentCredential.passwordData.isObfuscated = false
            unsetObfuscation(currentCredential)
            updatePasswordView(password, guessPasswordCombinations = false,
                currentCredential.passwordData.isObfuscated)
        }

        editPasswdImageView.setOnClickListener {

            val input = EditText(getBaseActivity())
            input.inputType = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            input.setText(generatedPassword.toRawFormattedPassword(), TextView.BufferType.EDITABLE)
            input.updatePadding(left = 32, right = 32)

            val filters = arrayOf<InputFilter>(LengthFilter(Constants.MAX_CREDENTIAL_PASSWD_LENGTH))
            input.setFilters(filters)

            //input.selectAll()
            //input.showSoftInputOnFocus = true
           // input.requestFocus()

            AlertDialog.Builder(editCredentialActivity)
                .setTitle(R.string.edit_password)
                .setMessage(R.string.edit_password_message)
                .setIcon(R.drawable.ic_baseline_edit_24)
                .setView(input)
                .setPositiveButton(android.R.string.ok) { dialog, which ->
                    val password = Password(input.text)
                    currentCredential.passwordData.isObfuscated = false
                    unsetObfuscation(currentCredential)
                    updatePasswordView(password, guessPasswordCombinations = true,
                        currentCredential.passwordData.isObfuscated)
                }
                .setNegativeButton(android.R.string.cancel) { dialog, which ->
                    dialog.cancel()
                }
                .show()

            true
        }

        passwdStrengthImageView.setOnClickListener {
            showPasswordStrength()
        }

        generatedPasswdView.setOnClickListener {
            if (generatedPassword.data.isNotEmpty()) {
                passwordPresentation =
                    if (multiLine) passwordPresentation.prev()
                    else passwordPresentation.next()
                refreshPasswordView(currentCredential)
            }
        }

        val buttonSave: Button = view.findViewById(R.id.button_save)
        buttonSave.setOnClickListener {

            if (generatedPassword.isEmpty()) {
                toastText(it.context, R.string.generate_password_first)
            }
            else {
                masterSecretKey?.let{ key ->
                    if (obfuscatePasswordRequired) {
                        DeobfuscationDialog.openObfuscationDialog(editCredentialActivity,
                            editCredentialActivity.getString(R.string.obfuscate_while_saving),
                            editCredentialActivity.getString(R.string.obfuscate_while_saving_message, DEFAULT_OBFUSCATIONABLE_SPECIAL_CHARS),
                            editCredentialActivity.getString(android.R.string.ok),
                            editCredentialActivity.getString(android.R.string.cancel))
                        { newObfuscationKey ->
                            if (newObfuscationKey != null) {
                                generatedPassword.obfuscate(newObfuscationKey)
                                obfuscationKey = newObfuscationKey

                                currentCredential.passwordData.isObfuscated = true
                                saveCredential(key, currentCredential)
                            }
                        }
                    }
                    else {
                        saveCredential(key, currentCredential)
                    }
                }
            }
        }
    }

    private fun getPinLength(): Int {
        val length = PreferenceService.getAsInt(PreferenceService.PREF_GENERATED_PIN_LENGTH, activity)
        return if (length > 0) {
            length
        } else {
            DEFAULT_PIN_LENGTH
        }
    }

    private fun tweakTabWeight(tabIndex: Int, weight: Float) {
        val layout =
            ((passwdTypeTab.getChildAt(0) as LinearLayout).getChildAt(tabIndex) as LinearLayout)
        val layoutParams = layout.layoutParams as LinearLayout.LayoutParams
        layoutParams.weight = weight
        layout.layoutParams = layoutParams
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("obfuscatePasswordRequired", obfuscatePasswordRequired)
    }


    private fun updatePasswordView(
        key: SecretKeyHolder,
        _originCredential: EncCredential
    ) {
        val password = if (!currentCredential.passwordData.password.isEmpty()) {
            SecretService.decryptPassword(key, currentCredential.passwordData.password)
        } else {
            SecretService.decryptPassword(key, _originCredential.passwordData.password)
        }
        updatePasswordView(
            password, guessPasswordCombinations = true,
            _originCredential.passwordData.isObfuscated
        )
    }

    private fun saveCredential(
        key: SecretKeyHolder,
        credential: EncCredential
    ) {
        val origCredential = editCredentialActivity.original
        if (origCredential != null) {
            val originPasswd =
                SecretService.decryptPassword(key, origCredential.passwordData.password)
            if (credential.isPersistent()
                && !generatedPassword.isEqual(originPasswd)
            ) {
                val messageId = if (credential.passwordData.isAllowedToRetainLastPassword())
                    R.string.message_password_changed_but_can_restore
                else
                    R.string.message_password_changed_no_restore
                AlertDialog.Builder(editCredentialActivity)
                    .setTitle(R.string.title_change_credential)
                    .setMessage(messageId)
                    .setIcon(android.R.drawable.ic_dialog_alert)
                    .setPositiveButton(R.string.yes_continue) { _, _ ->
                        updateCredential(key, credential, saveLastPassword = true)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                updateCredential(key, credential, saveLastPassword = false)
            }
            originPasswd.clear()
        } else {
            updateCredential(key, credential, saveLastPassword = false)
        }
    }

    private fun guessPasswordCombinations(password: Password) {

        passwordCombinations = ShowPasswordStrengthUseCase.guessPasswordCombinations(password)
        passwordCombinationsGuessed = true
    }

    private fun calcPasswordStrength() {
        passwordCombinations = if (isPassphraseSelected()) {
            passphraseGenerator.calcCombinationCount(buildPassphraseGeneratorSpec())
        } else if (isPasswordSelected()){
            passwordGenerator.calcCombinationCount(buildPasswordGeneratorSpec())
        } else if (isPinSelected()) {
            pinGenerator.calcCombinationCount(buildPinGeneratorSpec())
        } else {
            null
        }
        passwordCombinationsGuessed = false
    }

    private fun showPasswordStrength() {
        val combinations = passwordCombinations
        if (combinations != null) {

            val titleId =
                if (passwordCombinationsGuessed) R.string.password_strength_guessed
                else R.string.password_strength_from_generator
            ShowPasswordStrengthUseCase.showPasswordStrength(generatedPassword.length, combinations, titleId, editCredentialActivity)
        }
        else {
            toastText(activity,R.string.generate_password_first)
        }
    }

    private fun refreshPasswordView(credential: EncCredential) {
        updatePasswordView(generatedPassword, guessPasswordCombinations = passwordCombinationsGuessed,
            credential.passwordData.isObfuscated)
    }

    private fun updatePasswordView(password: Password, guessPasswordCombinations: Boolean, isObfuscated: Boolean) {
        getSecureActivity()?.let {
            generatedPassword = password
            masterSecretKey?.let { key ->
                currentCredential.passwordData.password = SecretService.encryptPassword(key, generatedPassword)
            }

            if (!generatedPassword.isEmpty()) {
                var spannedString =
                    PasswordColorizer.spannableObfusableString(
                        generatedPassword,
                        passwordPresentation,
                        isObfuscated,
                        it)
                generatedPasswdView.text = spannedString
                if (guessPasswordCombinations) {
                    guessPasswordCombinations(password)
                }
                else {
                    calcPasswordStrength()
                }
            }
            else {
                generatedPasswdView.text = getString(R.string.nothing_placeholder)
                passwordCombinations = null
            }
        }
    }

    private fun updateCredential(
        key: SecretKeyHolder,
        credential: EncCredential,
        saveLastPassword: Boolean
    ) {
        val encPassword = SecretService.encryptPassword(key, generatedPassword)
        generatedPassword.clear()

        if (saveLastPassword) {
            editCredentialActivity.original?.let { original ->
                credential.passwordData.retainPassword(original.passwordData)
            }
        }
        credential.passwordData.password = encPassword
        LabelService.defaultHolder.updateLabelsForCredential(key, credential)

        editCredentialActivity.credentialViewModel.updateCredentialExpiry(credential, key, editCredentialActivity, considerExpiredForThePast = true)
        editCredentialActivity.saved = true
        editCredentialActivity.reply(obfuscationKey)
    }

    private fun generatePassword() : Password {

        if (isPassphraseSelected()) {
            val spec = buildPassphraseGeneratorSpec()
            return passphraseGenerator.generate(spec)
        }
        else if (isPasswordSelected()) {
            val spec = buildPasswordGeneratorSpec()
            return passwordGenerator.generate(spec)
        }
        else if (isPinSelected()) {
            val spec = buildPinGeneratorSpec()
            return pinGenerator.generate(spec)
        }
        else {
            throw IllegalStateException("Unknown generator")
        }

    }

    private fun isPassphraseSelected() : Boolean {
        return passwdTypeTab.selectedTabPosition == 0
    }

    private fun isPasswordSelected() : Boolean {
        return passwdTypeTab.selectedTabPosition == 1
    }

    private fun isPinSelected() : Boolean {
        return passwdTypeTab.selectedTabPosition == 2
    }

    private fun getPreferedTab(): TabLayout.Tab? {
        if (getPref(PreferenceService.PREF_USE_PREUDO_PHRASE)) {
            return passwdTypeTab.getTabAt(0)
        }
        else {
            return passwdTypeTab.getTabAt(1)
        }
    }

    private fun buildPassphraseGeneratorSpec(): PassphraseGeneratorSpec {
        val passphraseStrength = getCheckedStrength(PASSPHRASE_STRENGTH_DEFAULT)
        return PassphraseGeneratorSpec(
            strength = passphraseStrength,
            wordBeginningUpperCase = switchUpperCaseChar.isChecked,
            addDigit = switchAddDigit.isChecked,
            addSpecialChar = switchAddSpecialChar.isChecked,
            useExtendedSpecialChars = PreferenceService.getAsBool(PREF_USE_EXTENDED_SPECIAL_CHARS, null),
            wordCount = if (useLengthSlider) selectedPassphraseLength / PASSPHRASE_STEP else null,
        )
    }

    private fun buildPasswordGeneratorSpec(): PasswordGeneratorSpec {
        val passwordStrength = getCheckedStrength(PASSWORD_STRENGTH_DEFAULT)
        return PasswordGeneratorSpec(
            strength = passwordStrength,
            noUpperCase = !switchUpperCaseChar.isChecked,
            noDigits = !switchAddDigit.isChecked,
            noSpecialChars = !switchAddSpecialChar.isChecked,
            useExtendedSpecialChars = PreferenceService.getAsBool(PREF_USE_EXTENDED_SPECIAL_CHARS, null),
            length = if (useLengthSlider) selectedPasswordLength else null,
        )
    }

    private fun getCheckedStrength(fallback: SecretStrength): SecretStrength {
        return when (radioStrength.checkedRadioButtonId) {
            R.id.radio_strength_normal -> SecretStrength.NORMAL
            R.id.radio_strength_strong -> SecretStrength.STRONG
            R.id.radio_strength_super_strong -> SecretStrength.ULTRA
            R.id.radio_strength_extreme -> SecretStrength.EXTREME
            R.id.radio_strength_hyper -> SecretStrength.HYPER
            else -> fallback
        }
    }

    private fun configureLengthSliderForSelectedTab() {
        val isPassphrase = isPassphraseSelected()
        val min = (if (isPassphrase) MIN_PASSPHRASE_LENGTH else MIN_PASSWORD_LENGTH).toFloat()
        val max = (if (isPassphrase) MAX_PASSPHRASE_LENGTH else MAX_PASSWORD_LENGTH).toFloat()
        val step = (if (isPassphrase) PASSPHRASE_STEP else PASSWORD_STEP).toFloat()
        val target = (if (isPassphrase) selectedPassphraseLength else selectedPasswordLength)
            .toFloat()
            .coerceIn(min, max)

        // Expand range and clear stepSize before setting value so Material Slider never throws on tab switches
        lengthSlider.stepSize = 0f
        lengthSlider.valueFrom = minOf(lengthSlider.valueFrom, min)
        lengthSlider.valueTo = maxOf(lengthSlider.valueTo, max)
        lengthSlider.value = target
        lengthSlider.valueFrom = min
        lengthSlider.valueTo = max
        lengthSlider.stepSize = step

        sliderLengthMin.text = min.toInt().toString()
        sliderLengthMax.text = max.toInt().toString()
        updateLengthSliderLabel(target.toInt())
    }

    private fun updateLengthSliderLabel(lengthInChars: Int) {
        sliderLengthValue.text = if (isPassphraseSelected()) {
            val words = lengthInChars / PASSPHRASE_STEP
            getString(R.string.passwd_length_pseudophrase_chars_words, lengthInChars, words)
        } else {
            getString(R.string.passwd_length_chars, lengthInChars)
        }
    }

    private fun persistLengthSliderState(lengthInChars: Int) {
        if (isPassphraseSelected()) {
            selectedPassphraseLength = lengthInChars
            PreferenceService.putInt(PreferenceService.PREF_GENERATED_PASSPHRASE_LENGTH, lengthInChars, activity)
        } else if (isPasswordSelected()) {
            selectedPasswordLength = lengthInChars
            PreferenceService.putInt(PreferenceService.PREF_GENERATED_PASSWD_LENGTH, lengthInChars, activity)
        }
    }

    private fun buildPinGeneratorSpec(): PinGeneratorSpec {
        return PinGeneratorSpec(
            length = pinNumberPicker.value
        )
    }

    private fun buildRadioButton(radioButton: RadioButton, passphraseStrength: SecretStrength) {
        val name = resources.getString(passphraseStrength.nameId)
        radioButton.text = name

        val prefDefaultPasswdStrength = PreferenceService.getAsString(PreferenceService.PREF_PASSWD_STRENGTH, getBaseActivity())
        val defaultPasswdStrength = getStrengthEnum(prefDefaultPasswdStrength)
        if (defaultPasswdStrength == passphraseStrength) {
            radioButton.isChecked = true
        }
    }

    private fun getPref(key: String): Boolean {
        return PreferenceService.getAsBool(key, getBaseActivity())
    }

    private fun getStrengthEnum(name: String?) : SecretStrength {
        name ?: return PASSPHRASE_STRENGTH_DEFAULT
        return SecretStrength.valueOf(name)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val editCredentialActivity = getBaseActivity() as EditCredentialActivity

        val id = item.itemId

        if (id == R.id.menu_configure_otp) {

            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.N_MR1) {

                AlertDialog.Builder(editCredentialActivity)
                    .setTitle(getString(R.string.configure_one_time_password))
                    .setMessage("Your current Android version doesn't support the required libraries to use OTP. Please update your Android to a newer one.")
                    .setIcon(R.drawable.otp_24_white)
                    .show()
            }
            else {

                val intent = Intent(editCredentialActivity, ConfigOtpActivity::class.java)
                currentCredential.applyExtras(intent)


                startForResult.launch(intent)
            }

            return true
        }
        if (id == R.id.menu_configure_passkey) {
            if (currentCredential.passkeyData != null) {
                val intent = Intent(editCredentialActivity, ConfigPasskeyActivity::class.java)
                currentCredential.applyExtras(intent)
                startForResult.launch(intent)
            }
            return true
        }
        if (id == R.id.menu_import_passkey) {
            showImportPasskeyChooserDialog()
            return true
        }
        if (id == R.id.menu_detach_credential) {

            masterSecretKey?.let{ key ->
                if (generatedPassword.data.isEmpty()) {
                    toastText(activity, R.string.generate_password_first)
                }
                else {
                    val encPassword = SecretService.encryptPassword(key, generatedPassword)
                    DetachHelper.detachPassword(editCredentialActivity,
                        currentCredential.user,
                        encPassword,
                        null,
                        passwordPresentation)


                }
            }

            return true
        }

        if (id == R.id.menu_copy_credential) {
            masterSecretKey?.let{ key ->
                if (generatedPassword.isEmpty()) {
                    toastText(activity, R.string.generate_password_first)
                }
                else {
                    getSecureActivity()?.let {
                        val encPassword = SecretService.encryptPassword(key, generatedPassword)
                        ClipboardUtil.copyEncPasswordWithCheck(encPassword, null, it)
                    }
                }
            }
            return true
        }
        if (id == R.id.menu_preserve_last_password) {
            if (currentCredential.passwordData.isAllowedToRetainLastPassword()) {
                currentCredential.passwordData.setAllowedToRetainPassword(false)
                item.isChecked = false

            }
            else {
                currentCredential.passwordData.setAllowedToRetainPassword(true)
                item.isChecked = true
            }

            updateRestoreLastPasswordMenuItems(editCredentialActivity.current)

            return true
        }

        if (id == R.id.menu_restore_last_password) {

            masterSecretKey?.let{ key ->

                val lastPasswd = currentCredential.passwordData.lastPassword?.let {
                    SecretService.decryptPassword(key, it)
                }
                if (lastPasswd.isNullOrBlank() || !lastPasswd.isValid()) {
                    toastText(activity, R.string.nothing_to_restore)
                }
                else {
                    currentCredential.passwordData.restoreRetained()
                    unsetObfuscation(currentCredential)
                    updatePasswordView(lastPasswd, guessPasswordCombinations = true,
                        currentCredential.passwordData.isObfuscated)
                }
            }

            return true
        }

        if (id == R.id.menu_deobfuscate_password) {

            masterSecretKey?.let{ key ->

                if (obfuscationKey != null) {
                    obfuscationKey?.let {
                        generatedPassword.obfuscate(it)
                        currentCredential.passwordData.isObfuscated = true
                        updatePasswordView(generatedPassword, guessPasswordCombinations = true,
                            currentCredential.passwordData.isObfuscated)
                    }

                    item.isChecked = false
                    unsetObfuscation(currentCredential)

                    toastText(context, R.string.deobfuscate_restored)
                }
                else {
                    context?.let { ctx ->
                        DeobfuscationDialog.openDeobfuscationDialogForCredentials(ctx) { newObfuscationKey ->
                            if (newObfuscationKey == null) {
                                return@openDeobfuscationDialogForCredentials
                            }

                            item.isChecked = true

                            obfuscationKey = newObfuscationKey
                            obfuscationKey?.let {
                                generatedPassword.deobfuscate(it)
                                currentCredential.passwordData.isObfuscated = false
                                updatePasswordView(generatedPassword, guessPasswordCombinations = true,
                                    currentCredential.passwordData.isObfuscated)
                            }
                            updateObfuscationMenuItems(currentCredential)

                            toastText(ctx, R.string.password_deobfuscated)
                        }
                    }
                }
            }
            return true
        }

        if (id == R.id.menu_obfuscate_password) {
            obfuscatePasswordRequired = !obfuscatePasswordRequired
            updateObfuscationRequired(item)

            if (obfuscatePasswordRequired) {
                toastText(context, R.string.obfuscate_while_saving_toast)
            }
            return true
        }

        return super.onOptionsItemSelected(item)
    }

    private fun updateObfuscationRequired(item: MenuItem) {
        item.isChecked = obfuscatePasswordRequired
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)
        inflater.inflate(R.menu.menu_credential_edit, menu)

        optionsMenu = menu

        val enableCopyPassword = PreferenceService.getAsBool(PreferenceService.PREF_ENABLE_COPY_PASSWORD, getBaseActivity())
        if (!enableCopyPassword) {
            menu.findItem(R.id.menu_copy_credential)?.isVisible = false
        }

        val enableOverlayFeature = PreferenceService.getAsBool(PreferenceService.PREF_ENABLE_OVERLAY_FEATURE, getBaseActivity())
        val inAutofillMode = editCredentialActivity.shouldPushBackAutoFill()
        if (inAutofillMode || !enableOverlayFeature) {
            menu.findItem(R.id.menu_detach_credential)?.isVisible = false
        }

        val hasPasskey = editCredentialActivity.current?.passkeyData != null
        menu.findItem(R.id.menu_configure_passkey)?.isVisible = hasPasskey

        updateObfuscationMenuItems(editCredentialActivity.current)
        updateRestoreLastPasswordMenuItems(editCredentialActivity.current)
    }

    private fun unsetObfuscation(credential: EncCredential?) {
        obfuscationKey?.clear()
        obfuscationKey = null
        updateObfuscationMenuItems(credential)
    }

    private fun updateObfuscationMenuItems(credential: EncCredential?) {
        val itemObfuscatePassword = optionsMenu?.findItem(R.id.menu_obfuscate_password)
        val itemDeobfuscatePassword = optionsMenu?.findItem(R.id.menu_deobfuscate_password)
        if (credential == null) {
            itemObfuscatePassword?.isVisible = true
            itemDeobfuscatePassword?.isVisible = false
        }
        credential?.let {
            if (it.passwordData.isObfuscated) {
                itemObfuscatePassword?.isVisible = false
                itemDeobfuscatePassword?.isVisible = true
            }
            else {
                itemObfuscatePassword?.isVisible = true
                itemDeobfuscatePassword?.isVisible = false
            }
        }

        itemObfuscatePassword?.let { updateObfuscationRequired(it) }
    }

    private fun updateRestoreLastPasswordMenuItems(credential: EncCredential?) {
        if (credential == null) {
            return
        }

        masterSecretKey?.let { key ->
            val lastPasswd = currentCredential.passwordData.lastPassword?.let {
                SecretService.decryptPassword(key, it)
            }
            val showRestoreLastPasswordOption = !lastPasswd.isNullOrBlank() && lastPasswd.isValid()
            optionsMenu?.findItem(R.id.menu_restore_last_password)?.isVisible = showRestoreLastPasswordOption
            optionsMenu?.findItem(R.id.menu_preserve_last_password)?.isChecked = currentCredential.passwordData.lastPassword != Encrypted.empty()

        }


    }

    @Suppress("DEPRECATION")
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == NfcActivity.ACTION_READ_NFC_TAG && resultCode == NfcActivity.ACTION_READ_NFC_TAG) {
            val scanned = data?.getStringExtra(NfcActivity.EXTRA_SCANNED_NDC_TAG_DATA)
            if (scanned != null) {
                importCxfPasskey(scanned)
            }
            else {
                toastText(activity, R.string.passkey_cannot_import_cxf)
            }
            return
        }

        val qrContent = QRCodeUtil.extractContentFromIntent(requestCode, resultCode, data)
        if (qrContent != null) {
            importCxfPasskey(qrContent)
        }
    }

    private fun showImportPasskeyChooserDialog() {
        val editCredentialActivity = getBaseActivity() as? EditCredentialActivity ?: return
        val options = mutableListOf<Pair<String, () -> Unit>>(
            getString(R.string.import_passkey_from_file) to { launchImportCxfFromFile() },
            getString(R.string.import_passkey_from_qr) to {
                QRCodeUtil.scanQRCode(this, getString(R.string.import_passkey_from_qr))
            }
        )
        if (NfcService.isNfcAvailable(editCredentialActivity)) {
            options.add(
                getString(R.string.import_passkey_from_nfc) to {
                    NfcService.scanNfcTag(this, readPlainText = true)
                }
            )
        }

        AlertDialog.Builder(editCredentialActivity)
            .setTitle(R.string.import_passkey)
            .setSingleChoiceItems(options.map { it.first }.toTypedArray(), -1) { dialogInterface, which ->
                options[which].second.invoke()
                dialogInterface.dismiss()
            }
            .setNegativeButton(android.R.string.cancel) { dialog, _ ->
                dialog.cancel()
            }
            .show()
    }

    private fun launchImportCxfFromFile() {
        val editCredentialActivity = getBaseActivity() as? EditCredentialActivity ?: return
        PermissionChecker.verifyReadStoragePermissions(editCredentialActivity)
        if (PermissionChecker.hasReadStoragePermissions(editCredentialActivity)) {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            val chooserIntent = Intent.createChooser(intent, getString(R.string.chooser_select_file_to_import))
            importCxfFileLauncher.launch(chooserIntent)
        }
    }

    private fun importCxfPasskey(rawCxf: String) {
        val editCredentialActivity = getBaseActivity() as? EditCredentialActivity ?: return
        val currentCredential = editCredentialActivity.current ?: return
        val key = masterSecretKey ?: return

        val newPasskeyData = PasskeyService.createPasskeyDataFromCxf(key, rawCxf)
        if (newPasskeyData == null) {
            toastText(editCredentialActivity, R.string.passkey_cannot_import_cxf)
            return
        }

        val newRpId = PasskeyConfig.fromJsonString(
            SecretService.decryptCommonString(key, newPasskeyData.encPasskeyConfig)
        )?.rpId ?: ""

        if (currentCredential.passkeyData != null) {
            val existingRpId = PasskeyService.decryptPasskeyConfig(key, currentCredential)?.rpId ?: ""
            AlertDialog.Builder(editCredentialActivity)
                .setTitle(R.string.passkey_overwrite_title)
                .setMessage(getString(R.string.passkey_overwrite_message, existingRpId, newRpId))
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    applyImportedPasskey(currentCredential, newPasskeyData, newRpId)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        else {
            applyImportedPasskey(currentCredential, newPasskeyData, newRpId)
        }
    }

    private fun applyImportedPasskey(
        credential: EncCredential,
        passkeyData: PasskeyData,
        rpId: String,
    ) {
        val editCredentialActivity = getBaseActivity() as? EditCredentialActivity ?: return
        credential.passkeyData = passkeyData
        credential.timeData.touchModify()
        editCredentialActivity.invalidateOptionsMenu()
        toastText(editCredentialActivity, getString(R.string.passkey_imported, rpId))
    }

    companion object {
        private const val MIN_PASSPHRASE_LENGTH = 16
        private const val MAX_PASSPHRASE_LENGTH = 64
        private const val PASSPHRASE_STEP = 4
        private const val MIN_PASSWORD_LENGTH = 12
        private const val MAX_PASSWORD_LENGTH = 60
        private const val PASSWORD_STEP = 1
    }

}