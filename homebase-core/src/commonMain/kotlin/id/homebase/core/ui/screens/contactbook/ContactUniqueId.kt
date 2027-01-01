package id.homebase.core.ui.screens.contactbook

import id.homebase.api.crypto.Md5

/** The key a contact is saved under, which opens their page whether or not they are saved. */
internal fun contactUniqueId(odinId: String): String = Md5.toGuidId(odinId.lowercase()).toString()
