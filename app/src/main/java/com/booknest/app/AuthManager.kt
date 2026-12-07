package com.booknest.app

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.UserProfileChangeRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

sealed class AuthState {
    data object NotConfigured : AuthState()
    data object SignedOut : AuthState()
    data class SignedIn(
        val uid: String,
        val email: String,
        val displayName: String
    ) : AuthState()
}

/**
 * Управляет аутентификацией пользователя через Firebase Authentication.
 * Безопасно деградирует в локальный режим, если google-services.json ещё не добавлен.
 */
class AuthManager(context: Context) {
    private val appContext = context.applicationContext
    private val firebaseAvailable: Boolean = runCatching {
        if (FirebaseApp.getApps(appContext).isEmpty()) {
            FirebaseApp.initializeApp(appContext) != null
        } else {
            true
        }
    }.getOrDefault(false)

    private val auth: FirebaseAuth? = if (firebaseAvailable) {
        runCatching { FirebaseAuth.getInstance() }.getOrNull()
    } else {
        null
    }

    private val _authState = MutableStateFlow(readCurrentState())
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val listener = FirebaseAuth.AuthStateListener {
        _authState.value = readCurrentState()
    }

    init {
        auth?.addAuthStateListener(listener)
    }

    private fun readCurrentState(): AuthState {
        val firebaseAuth = auth ?: return AuthState.NotConfigured
        val user = firebaseAuth.currentUser ?: return AuthState.SignedOut
        return AuthState.SignedIn(
            uid = user.uid,
            email = user.email.orEmpty(),
            displayName = user.displayName?.takeIf { it.isNotBlank() }
                ?: user.email?.substringBefore("@")
                ?: "Читатель"
        )
    }

    suspend fun signIn(email: String, password: String): Result<Unit> {
        val firebaseAuth = auth ?: return Result.failure(
            IllegalStateException("Firebase не настроен. Добавь app/google-services.json.")
        )
        return runCatching {
            firebaseAuth.signInWithEmailAndPassword(email.trim(), password).await()
            _authState.value = readCurrentState()
        }.recoverCatching { throw IllegalStateException(mapAuthError(it), it) }
    }

    suspend fun register(email: String, password: String, displayName: String): Result<Unit> {
        val firebaseAuth = auth ?: return Result.failure(
            IllegalStateException("Firebase не настроен. Добавь app/google-services.json.")
        )
        return runCatching {
            val result = firebaseAuth.createUserWithEmailAndPassword(email.trim(), password).await()
            val cleanName = displayName.trim()
            if (cleanName.isNotEmpty()) {
                val request = UserProfileChangeRequest.Builder()
                    .setDisplayName(cleanName)
                    .build()
                result.user?.updateProfile(request)?.await()
            }
            _authState.value = readCurrentState()
        }.recoverCatching { throw IllegalStateException(mapAuthError(it), it) }
    }

    suspend fun sendPasswordReset(email: String): Result<Unit> {
        val firebaseAuth = auth ?: return Result.failure(
            IllegalStateException("Firebase не настроен. Добавь app/google-services.json.")
        )
        return runCatching {
            firebaseAuth.sendPasswordResetEmail(email.trim()).await()
            Unit
        }.recoverCatching { throw IllegalStateException(mapAuthError(it), it) }
    }

    fun signOut() {
        auth?.signOut()
        _authState.value = readCurrentState()
    }

    fun close() {
        auth?.removeAuthStateListener(listener)
    }

    private fun mapAuthError(error: Throwable): String = when (error) {
        is FirebaseAuthInvalidUserException -> "Аккаунт с таким email не найден."
        is FirebaseAuthInvalidCredentialsException -> "Неверный email или пароль."
        is FirebaseAuthUserCollisionException -> "Этот email уже зарегистрирован."
        is FirebaseAuthWeakPasswordException -> "Слишком простой пароль (минимум 6 символов)."
        is FirebaseNetworkException -> "Нет подключения к сети. Проверь интернет."
        else -> error.localizedMessage ?: "Ошибка входа. Попробуй ещё раз."
    }
}
