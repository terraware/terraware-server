package com.terraformation.backend.customer

import com.terraformation.backend.db.MismatchedStateException

class RecentLoginRequiredException : MismatchedStateException("Sign in again to access this page")
