package id.homebase.api.youauth

import id.homebase.api.client.drives.TargetDrive
import kotlin.uuid.Uuid

/** An app the client and the server both know by a fixed pair: a sign-in names it by [slug], the socket by [id]. */
data class HomebaseApp(val slug: String, val id: Uuid, val drives: List<TargetDrive> = emptyList())
