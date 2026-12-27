package com.limcore.vpn.data

/** Stable import failures. Clients supply localized messages in the current app language. */
enum class ProfileProblem {
    INVALID_URL, MULTIPLE_URLS, ONE_CONFIG_REQUIRED, NO_CONFIGS, EMPTY_SUBSCRIPTION, DUPLICATE,
    DEVICE_LIMIT, HWID_REQUIRED, INCOMPLETE_DOWNLOAD,
}

class ProfileException(val problem: ProfileProblem) : IllegalArgumentException(problem.name)
