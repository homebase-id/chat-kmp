package id.homebase.core.location

import id.homebase.api.youauth.AppSession
import id.homebase.core.config.LOCATION_APP_SLUG

/** This device's sign-in to the Location app, which owns the Location drive and its emergency circle; the app's own sign-in brings it. */
val locationAppSession = AppSession(LOCATION_APP_SLUG)
