package dev.sebastiano.ciacola.inspector.insights

/**
 * Typed exceptions thrown by `/v1/systemone` client, credential resolution, and calibration gates.
 */
sealed class SystemOneException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class SystemOneConfigurationException(
    message: String,
    cause: Throwable? = null,
) : SystemOneException(message, cause)

class SystemOneCredentialException(
    message: String,
    cause: Throwable? = null,
) : SystemOneException(message, cause)

class SystemOneTimeoutException(
    message: String,
    cause: Throwable? = null,
) : SystemOneException(message, cause)

class SystemOneHttpException(
    val statusCode: Int,
    message: String,
    cause: Throwable? = null,
) : SystemOneException(message, cause)

class SystemOneProtocolException(
    message: String,
    cause: Throwable? = null,
) : SystemOneException(message, cause)

class SystemOneCalibrationException(
    val calibrationResult: CalibrationResult,
    message: String,
) : SystemOneException(message)
