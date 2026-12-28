package id.homebase.api.client.drives.files

import id.homebase.api.client.contacts.PeerKey

/** Nobody has a key to seal to. */
internal val noSeals = RecipientSeals { to -> to.associateWith { PeerKey.NoDrive } }
