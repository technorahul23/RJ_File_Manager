// Copied from Family Vault vault/src/main/java/com/familyvault/app/KeystoreBox.kt at commit ae75b70;
// changes: only the SecretBox interface is copied (unchanged); the KeystoreBox class is replaced by DpapiBox.
package familyvault.core

/** Seals small secrets. [KeystoreBox] seals with a Keystore key; [RecoverableBox] (T7) also lets the recovery passphrase open them. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray

    fun open(blob: ByteArray): ByteArray

    /** False for a blob in an older format that should be sealed again ([RecoverableBox]). */
    fun isCurrent(blob: ByteArray): Boolean = true
}
