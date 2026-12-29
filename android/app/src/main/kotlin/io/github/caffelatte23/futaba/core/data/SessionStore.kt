package io.github.caffelatte23.futaba.core.data

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Session(
    val uid: String,
    val email: String,
    val token: String,
) {
    // The token is a bearer secret: keep it out of logs and exception messages.
    override fun toString() = "Session(uid=$uid)"
}

/** The server session. Read synchronously from SharedPreferences at construction so startup needs no I/O wait. */
class SessionStore(
    private val prefs: SharedPreferences,
) {
    private val lock = Any()
    private val state = MutableStateFlow(read())
    val session: StateFlow<Session?> = state

    // One lock around the write and the publication, so preferences and the flow never end on different values.
    fun save(session: Session) =
        synchronized(lock) {
            prefs.edit {
                putString(UID, session.uid)
                putString(EMAIL, session.email)
                putString(TOKEN, session.token)
            }
            state.value = session
        }

    fun clear() = synchronized(lock) { clearLocked() }

    /** Clears only while [session] is still the stored one, so a late 401 cannot sign out a newer sign-in. */
    fun clearIf(session: Session) =
        synchronized(lock) {
            if (state.value == session) clearLocked()
        }

    private fun clearLocked() {
        prefs.edit {
            remove(UID)
            remove(EMAIL)
            remove(TOKEN)
        }
        state.value = null
    }

    private fun read(): Session? {
        val uid = prefs.getString(UID, null)
        val email = prefs.getString(EMAIL, null)
        val token = prefs.getString(TOKEN, null)
        return if (uid != null && email != null && token != null) Session(uid, email, token) else null
    }

    private companion object {
        const val UID = "uid"
        const val EMAIL = "email"
        const val TOKEN = "token"
    }
}
