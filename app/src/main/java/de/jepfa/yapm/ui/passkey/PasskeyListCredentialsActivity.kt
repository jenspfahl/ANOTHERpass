package de.jepfa.yapm.ui.passkey

import de.jepfa.yapm.ui.credential.ListCredentialsActivity

/**
 * Dedicated standard-launch-mode entry point for Credential Provider requests so activity results
 * are reliably returned to Credential Manager even if [ListCredentialsActivity] is already open.
 */
class PasskeyListCredentialsActivity : ListCredentialsActivity()
