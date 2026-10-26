package com.studyplanner.app.crypto

import android.content.Context
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.studyplanner.app.data.Profile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.SecureRandom

enum class VaultState { NEEDS_SETUP, LOCKED, UNLOCKED }

/** What an unlock attempt resolved to. */
enum class UnlockResult { FAILED, REAL, DECOY, LOCKDOWN }

/**
 * Orchestrates the key hierarchy and the three-password behaviour.
 *
 * Four password slots each store `salt(16) || AES-GCM-sealed(payload)`:
 *  - **real**     → the master private keyset; opens the REAL profile.
 *  - **decoy**    → a random marker; opens the innocent DECOY profile.
 *  - **lockdown** → a random marker; typing it is the self-destruct: the key
 *                   slots and hardware key are destroyed on the spot (see
 *                   [destroyKeys]) and [UnlockResult.LOCKDOWN] tells the caller
 *                   to wipe everything else.
 *  - **recovery** → the master private keyset, unlocked by the recovery code;
 *                   for when the real password is forgotten.
 */
object Vault {

    private const val SALT_LEN = 16
    private const val MARKER_LEN = 32
    private val rng = SecureRandom()

    private lateinit var dir: File
    private val _state = MutableStateFlow(VaultState.NEEDS_SETUP)
    val state: StateFlow<VaultState> = _state.asStateFlow()
    private val _profile = MutableStateFlow<Profile?>(null)
    val activeProfile: StateFlow<Profile?> = _profile.asStateFlow()

    @Volatile private var privateBytes: ByteArray? = null
    @Volatile private var cachedDecryptor: HybridDecrypt? = null
    @Volatile private var cachedEncryptor: HybridEncrypt? = null

    private val publicFile get() = File(dir, "master_public.tink")
    private val realSlot get() = File(dir, "slot_real.bin")
    private val decoySlot get() = File(dir, "slot_decoy.bin")
    private val lockdownSlot get() = File(dir, "slot_lockdown.bin")
    private val recoverySlot get() = File(dir, "slot_recovery.bin")

    fun init(context: Context) {
        dir = File(context.filesDir, "vault").apply { mkdirs() }
        _state.value = if (realSlot.exists() && publicFile.exists()) {
            VaultState.LOCKED
        } else {
            VaultState.NEEDS_SETUP
        }
    }

    val isSetup: Boolean get() = _state.value != VaultState.NEEDS_SETUP

    /**
     * First-run setup. Creates the master key pair and all four slots, and
     * returns the recovery code to show the user exactly once.
     */
    fun setup(real: CharArray, decoy: CharArray, lockdown: CharArray): String {
        HardwareKey.ensure()
        val priv = MasterKeys.newPrivateKeysetBytes()
        try {
            publicFile.writeBytes(MasterKeys.publicBytesFrom(priv))
            writeSlot(realSlot, priv) { salt -> Kdf.deriveFromPassword(real, salt) }
            writeSlot(decoySlot, randomMarker()) { salt -> Kdf.deriveFromPassword(decoy, salt) }
            writeSlot(lockdownSlot, randomMarker()) { salt -> Kdf.deriveFromPassword(lockdown, salt) }

            val code = RecoveryCode.generate()
            val recChars = RecoveryCode.normalize(code)
            try {
                writeSlot(recoverySlot, priv) { salt -> Kdf.deriveFromRecoveryCode(recChars, salt) }
            } finally {
                recChars.fill('\u0000')
            }
            _state.value = VaultState.LOCKED
            return code
        } finally {
            priv.fill(0)
        }
    }

    fun unlock(password: CharArray): UnlockResult {
        // Decoy and lockdown are checked first so they always win over a match
        // that the attacker might also stumble into.
        if (openSlot(decoySlot) { salt -> Kdf.deriveFromPassword(password, salt) } != null) {
            return enterDecoy()
        }
        if (openSlot(lockdownSlot) { salt -> Kdf.deriveFromPassword(password, salt) } != null) {
            destroyKeys()
            return UnlockResult.LOCKDOWN
        }
        val realPlain = openSlot(realSlot) { salt -> Kdf.deriveFromPassword(password, salt) }
        if (realPlain != null) return enterReal(realPlain)
        return UnlockResult.FAILED
    }

    /** Recovery code opens the real profile (for when the real password is forgotten). */
    fun unlockWithRecovery(code: CharArray): UnlockResult {
        val plain = openSlot(recoverySlot) { salt -> Kdf.deriveFromRecoveryCode(code, salt) }
            ?: return UnlockResult.FAILED
        return enterReal(plain)
    }

    /**
     * The point of no return for the self-destruct. Erases the key slots and the hardware binding key, so
     * every encrypted file — local or in the cloud — is unreadable from here on, then forgets what's in memory.
     * Idempotent, and leaves the state alone so the UI doesn't flash the setup screen before the wipe screen.
     */
    fun destroyKeys() {
        privateBytes?.fill(0)
        privateBytes = null
        cachedDecryptor = null
        cachedEncryptor = null
        _profile.value = null
        runCatching { HardwareKey.destroy() }
        if (::dir.isInitialized) {
            dir.listFiles()?.forEach { it.delete() }
            dir.mkdirs()
        }
    }

    fun lock() {
        privateBytes?.fill(0)
        privateBytes = null
        cachedDecryptor = null
        _profile.value = null
        if (_state.value == VaultState.UNLOCKED) _state.value = VaultState.LOCKED
    }

    /** Always available — loads the real public key (used by the recorder). */
    fun encryptor(): HybridEncrypt =
        cachedEncryptor ?: MasterKeys.encryptor(publicFile.readBytes()).also { cachedEncryptor = it }

    /** Non-null only in the REAL profile while unlocked. */
    fun decryptor(): HybridDecrypt? {
        val priv = privateBytes ?: return null
        return cachedDecryptor ?: MasterKeys.decryptor(priv).also { cachedDecryptor = it }
    }

    // --- internals ---

    private fun enterReal(privPlain: ByteArray): UnlockResult {
        privateBytes = privPlain
        cachedDecryptor = null
        _profile.value = Profile.REAL
        _state.value = VaultState.UNLOCKED
        return UnlockResult.REAL
    }

    private fun enterDecoy(): UnlockResult {
        privateBytes = null
        cachedDecryptor = null
        _profile.value = Profile.DECOY
        _state.value = VaultState.UNLOCKED
        return UnlockResult.DECOY
    }

    private fun randomMarker() = ByteArray(MARKER_LEN).also { rng.nextBytes(it) }

    private fun newSalt() = ByteArray(SALT_LEN).also { rng.nextBytes(it) }

    private inline fun writeSlot(file: File, secret: ByteArray, deriveKek: (ByteArray) -> ByteArray) {
        val salt = newSalt()
        val kek = deriveKek(salt)
        try {
            file.writeBytes(salt + AeadBox.seal(kek, secret))
        } finally {
            kek.fill(0)
        }
    }

    /** Returns the slot's plaintext payload if the key matches, else null. */
    private inline fun openSlot(file: File, deriveKek: (ByteArray) -> ByteArray): ByteArray? {
        if (!file.exists()) return null
        val raw = file.readBytes()
        if (raw.size <= SALT_LEN) return null
        val salt = raw.copyOfRange(0, SALT_LEN)
        val blob = raw.copyOfRange(SALT_LEN, raw.size)
        val kek = deriveKek(salt)
        return try {
            AeadBox.open(kek, blob)
        } finally {
            kek.fill(0)
        }
    }
}
