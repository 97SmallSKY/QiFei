package com.example.data

import com.example.data.DiagnosticEvent.SYNC_FAILED
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

fun handleFirestoreError(error: Throwable, operationType: OperationType) {
    val firestoreError = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
    if (firestoreError == null && error is CancellationException) return
    val rootError = firestoreError ?: (error as? Exception) ?: return
    AppDiagnosticLogger.error(SYNC_FAILED, rootError, operationType)
}
