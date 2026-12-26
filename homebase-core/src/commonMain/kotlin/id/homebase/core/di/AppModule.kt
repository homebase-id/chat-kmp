@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.di

import id.homebase.api.di.ContactsCredentials
import id.homebase.api.client.contacts.ContactKeys
import id.homebase.api.client.mail.MailProvider
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.coroutines.backgroundCpuDispatcher
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.core.config.WEBDROP_APP
import id.homebase.core.config.drivesSyncedOnceOpened
import id.homebase.core.config.stickerLabeledDrive
import id.homebase.core.startup.ForegroundSession
import id.homebase.core.ui.screens.settings.PhotosSetUpViewModel
import id.homebase.photobase.ui.PhotoDeviceSave
import id.homebase.photobase.ui.PhotoShareExport
import id.homebase.photobase.ui.PhotoMomentFiles
import id.homebase.chat.moments.MomentShareViewModel
import id.homebase.chat.conversationlist.ChatRecipients
import id.homebase.chat.conversationlist.RecipientOrder
import id.homebase.photobase.ui.exportOriginal
import org.koin.core.scope.Scope
import id.homebase.api.client.storage.StorageQuota
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.coroutines.supervisedScope
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.RecipientSeals
import id.homebase.api.client.drives.upload.DriveUploadProvider
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlin.time.Duration.Companion.seconds
import id.homebase.api.youauth.YouAuthState
import id.homebase.chat.calling.CallEventDescriptor
import id.homebase.core.ui.screens.email.secrets.EmailSecretsViewModel
import id.homebase.core.ui.screens.email.setup.EmailSetupViewModel
import id.homebase.core.ui.screens.email.EmailService
import id.homebase.core.ui.screens.email.EmailStream
import id.homebase.core.config.getEmailPermissionExtensionConfig
import id.homebase.core.ui.screens.email.settings.EmailSettingsViewModel
import id.homebase.core.ui.screens.email.mode.EmailModeSwitchViewModel
import id.homebase.core.ui.screens.email.EmailViewModel
import id.homebase.core.email.EmailPreferences
import co.touchlab.kermit.Logger
import coil3.ImageLoader
import id.homebase.chat.viewonce.evictMemoryFor
import id.homebase.api.file.scratchDir
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.di.apiModule
import id.homebase.api.file.CacheAudit
import id.homebase.api.file.CacheSweeper
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.wipeOutboxStaging
import id.homebase.api.client.upgrade.IdentityUpgradeProvider
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.dataUpgradeReturnUrl

import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.auth.ownName
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.sync.DriveSyncManager
import id.homebase.core.config.photosLabeledDrive
import id.homebase.api.sync.DriveSyncPolicy
import kotlin.time.Duration.Companion.days
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.auth.login.LoginViewModel
import id.homebase.chat.addgroupmembers.AddGroupMembersViewModel
import id.homebase.chat.archivedconversations.ArchivedConversationsViewModel
import id.homebase.chat.contactcard.VCardDescriptorFactory
import id.homebase.chat.conversationlist.ConversationListViewModel
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.conversationmedia.ConversationMediaViewModel
import id.homebase.chat.services.sticker.StickerService
import id.homebase.chat.services.sticker.StickerStream
import id.homebase.chat.conversationsettings.ConversationSettingsViewModel
import id.homebase.chat.createconversation.CreateConversationViewModel
import id.homebase.chat.createconversationgroup.CreateConversationGroupViewModel
import id.homebase.chat.data.ConversationState
import id.homebase.chat.dice.DiceRollPreferences
import id.homebase.chat.event.EventReminderPreferences
import id.homebase.chat.event.EventReminderService
import id.homebase.chat.editconversationgroup.EditConversationGroupViewModel
import id.homebase.chat.groupsettings.GroupSettingsViewModel
import id.homebase.chat.messageinfo.MessageInfoViewModel
import id.homebase.chat.selectmembers.SelectMembersViewModel
import id.homebase.api.client.liverelay.LiveRelayProvider
import id.homebase.api.client.calling.IceServersProvider
import id.homebase.api.client.websockets.StunUrlStore
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.calling.CallDismissal
import id.homebase.chat.calling.CallViewModel
import id.homebase.chat.calling.history.CallLogDeleter
import id.homebase.chat.calling.history.CallsViewModel
import id.homebase.chat.services.calling.history.CallHistoryService
import id.homebase.core.calling.CallsPreferences
import id.homebase.chat.services.calling.CallIceServerSource
import id.homebase.chat.services.calling.CallService
import id.homebase.chat.services.calling.platformRingbackTone
import id.homebase.chat.services.calling.platformCallEngineFactory
import id.homebase.chat.services.livelocation.LiveLocationShareService
import id.homebase.chat.services.livelocation.LiveShareReadiness
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.permissions.isLocationPermissionGranted
import id.homebase.core.location.emergency.EmergencyLocateService
import id.homebase.core.location.emergency.EmergencyLocateStore
import id.homebase.chat.services.livelocation.LiveLocationReceiveStore
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.viewonce.ViewOnceActions
import id.homebase.chat.agentui.AgentUiTreeLoader
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.chat.viewonce.ViewOncePayloadLoader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.XorIdUtil
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.ChatMediaAutoSaveService
import id.homebase.chat.moments.MomentPhotoCopyService
import id.homebase.chat.moments.MomentShareService
import id.homebase.chat.moments.MomentPhotoLibrary
import id.homebase.photobase.backup.MomentCopies
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.SurfacedListener
import id.homebase.chat.services.ChatNotificationMessageResolver
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.ChatServerHistory
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.upload.PayloadBundleEncryptionService
import id.homebase.upload.PayloadCacheSeeder
import id.homebase.upload.PayloadBundleEncryptor
import id.homebase.upload.OptimisticLocalWriter
import id.homebase.upload.UploadService
import id.homebase.chat.services.outbox.OptimisticWriterPort
import id.homebase.chat.services.ShareSuggestionDonor
import id.homebase.chat.services.StatusMessageData
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.chat.services.convo.ConversationLoader
import id.homebase.chat.services.convo.ConversationMapper
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.GroupHealConversationOps
import id.homebase.core.config.chatTargetDrive
import id.homebase.chat.services.convo.GroupHealService
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.chat.services.convo.LocalLastReadUpdater
import id.homebase.chat.services.convo.StatusMessageSender
import id.homebase.chat.services.MessageLookup
import id.homebase.chat.services.convo.PostCreateIntroductionPreflightBus
import id.homebase.core.contacts.ConnectionCacheRepository
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.contacts.ContactService
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.chat.services.outbox.LocalAppDataLocks
import id.homebase.core.contacts.ConnectionRequestService
import id.homebase.core.ChatNotificationActions
import id.homebase.core.NotificationActionBridge
import id.homebase.core.NotificationActions
import id.homebase.core.audio.DefaultVoiceNotePlayback
import id.homebase.core.audio.ProximityAudioRouter
import id.homebase.core.audio.VoiceNotePlayback
import id.homebase.core.audio.getProximityAudioRouter
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.auth.ServerOnlineQualifier
import id.homebase.core.auth.toConnectionStatus
import id.homebase.core.avatars.OwnerAvatarStatus
import id.homebase.core.util.PlatformInfo
import id.homebase.core.vault.VaultPreferences
import id.homebase.api.client.diagnostics.ServerIpCapture
import id.homebase.core.contactbook.ContactBookPreferences
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.core.contactbook.ContactOverrideStore
import id.homebase.core.contactbook.EmergencyContactReceiveService
import id.homebase.core.contactbook.EmergencyContactService
import id.homebase.core.ui.screens.card.CardPreferences
import id.homebase.core.ui.screens.card.CardRepository
import id.homebase.core.ui.screens.card.ProfileRepositoryCardStore
import id.homebase.core.ui.screens.card.CardTapShare
import id.homebase.core.ui.screens.card.CardPhotoStore
import id.homebase.core.ui.screens.card.CardTileStore
import id.homebase.core.ui.screens.card.DefaultProfileCardSource
import id.homebase.core.ui.screens.card.DriveCardPhotoStore
import id.homebase.core.ui.screens.card.ProfileCardSource
import id.homebase.core.ui.screens.card.ProfileCardViewModel
import id.homebase.chat.profilecard.ProfileCardSender
import id.homebase.core.ui.screens.card.createCardHost
import id.homebase.core.ui.screens.card.CardViewerViewModel
import id.homebase.core.ui.screens.card.PeerCardLoader
import id.homebase.core.ui.screens.contactbook.CircleMemberPickerViewModel
import id.homebase.core.ui.screens.contactbook.ContactBookViewModel
import id.homebase.core.ui.screens.contactbook.ContactCardImport
import id.homebase.core.ui.screens.contactbook.ShareContactPickerViewModel
import id.homebase.core.ui.screens.contactbook.add.AddContactViewModel
import id.homebase.core.ui.screens.contactbook.detail.ContactDetailViewModel
import id.homebase.core.ui.screens.contactbook.settings.ContactBookSettingsViewModel
import id.homebase.core.ui.screens.vault.VaultService
import id.homebase.core.ui.screens.vault.VaultStream
import id.homebase.core.ui.screens.vault.settings.VaultSettingsViewModel
import id.homebase.core.share.MomentShareFlowState
import id.homebase.core.share.InAppShare
import id.homebase.core.ui.screens.vault.VaultUploaderService
import id.homebase.core.vault.VaultFileSaver
import id.homebase.core.ui.screens.vault.VaultViewModel
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.ui.screens.webdrop.WebDropService
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.ui.screens.webdrop.WebDropStream
import id.homebase.core.ui.screens.webdrop.WebDropViewModel
import id.homebase.core.ui.screens.filesync.FilesyncRepository
import id.homebase.core.ui.screens.filesync.FilesyncViewModel
import id.homebase.core.ui.screens.openedfile.DefaultOpenedFileGateway
import id.homebase.core.ui.screens.openedfile.OpenedFileGateway
import id.homebase.core.ui.screens.openedfile.OpenedFileViewModel
import id.homebase.core.ui.screens.filesync.FilesyncEditor
import id.homebase.core.ui.screens.filesync.FilesyncRecentViewModel
import id.homebase.core.ui.screens.filesync.FilesyncTrashViewModel
import id.homebase.core.ui.screens.filesync.FilesyncDiscussions
import id.homebase.api.client.connections.CircleShareKeyProvider
import id.homebase.core.ui.screens.filesync.FilesyncSharingSetup
import id.homebase.core.ui.screens.filesync.FilesyncSharing
import id.homebase.core.ui.screens.filesync.FilesyncShareMessages
import id.homebase.core.ui.screens.filesync.FilesyncShareUpkeep
import id.homebase.core.ui.screens.filesync.FilesyncUploader
import id.homebase.core.ui.screens.filesync.FilesyncShareFlowState
import id.homebase.core.ui.screens.vault.VaultShareFlowState
import id.homebase.core.ui.screens.filesync.FilesyncUploadQueue
import id.homebase.core.ui.screens.filesync.FilesyncMemberWrites
import id.homebase.core.ui.screens.filesync.FilesyncPeerSends
import id.homebase.core.feed.FeedPreferences
import id.homebase.core.filesync.FilesyncPreferences
import id.homebase.core.config.getPhotobasePermissionExtensionConfig
import id.homebase.core.photobase.PhotoBackupTrigger
import id.homebase.core.photobase.PhotobasePreferences
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.core.util.isWeb
import id.homebase.photobase.gallery.photoGalleryStore
import id.homebase.photobase.gallery.photoDayIndex
import id.homebase.photobase.gallery.newPhotoRecords
import id.homebase.photobase.PhotobaseUninstallCleanup
import id.homebase.photobase.gallery.PhotoGalleryStore
import id.homebase.photobase.gallery.HttpPhotoMoveServer
import id.homebase.photobase.gallery.PhotoMover
import id.homebase.photobase.info.DrivePhotoInfoSource
import id.homebase.photobase.info.PhotoHeaderEditor
import id.homebase.photobase.info.PhotoInfoSource
import id.homebase.photobase.gallery.PhotoMoveServer
import id.homebase.photobase.gallery.PhotoShelf
import id.homebase.api.client.drives.cache.DedicatedThumbCache
import id.homebase.photobase.ui.PhotoGalleryViewModel
import id.homebase.photobase.ui.PhotoLibraryViewModel
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.api.client.drives.files.FileVersionTag
import id.homebase.photobase.PhotobaseRecord
import id.homebase.photobase.social.PhotoActionService
import id.homebase.photobase.social.PhotoCommentsService
import id.homebase.photobase.gallery.PhotoAlbumList
import id.homebase.photobase.gallery.PhotoAlbumSource
import id.homebase.photobase.gallery.PhotoAlbums
import id.homebase.photobase.gallery.photosTagged
import id.homebase.photobase.gallery.OpenGallery
import id.homebase.photobase.gallery.AlbumKind
import id.homebase.photobase.backup.PhoneFolders
import id.homebase.photobase.gallery.ensurePhoneFolder
import id.homebase.photobase.gallery.PhotoGalleries
import id.homebase.photobase.backup.AssetHasher
import id.homebase.photobase.backup.BackgroundUploaderContext
import id.homebase.photobase.backup.BackupLedger
import id.homebase.photobase.backup.holdsBulkSends
import id.homebase.photobase.backup.BackupRequestBuilder
import id.homebase.photobase.backup.BackupOutboxResults
import id.homebase.photobase.backup.BackupPushSchedule
import id.homebase.photobase.backup.BackupSettingsStore
import id.homebase.photobase.backup.HashedExports
import id.homebase.photobase.backup.OutboxBackupUploader
import id.homebase.photobase.backup.PhotoBackupController
import id.homebase.photobase.backup.FolderImport
import id.homebase.photobase.backup.KeyValueFolderImportStore
import id.homebase.photobase.backup.PhotoDrops
import id.homebase.photobase.backup.importFolders
import id.homebase.photobase.backup.droppedFileReader
import id.homebase.photobase.backup.PhotoBackupEntry
import id.homebase.photobase.backup.PhotoBackupRun
import id.homebase.photobase.backup.ServerBackupDedupe
import id.homebase.photobase.backup.createPhotoBackupPlatform
import id.homebase.photobase.ui.BackupSettingsViewModel
import id.homebase.photobase.PhotobaseConfigFile
import id.homebase.photobase.ui.PhotobaseSettingsViewModel
import id.homebase.photobase.ui.PhotobaseSetupViewModel
import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.core.ui.screens.vault.note.VaultNoteEditorViewModel
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import id.homebase.core.config.getPermissionExtensionConfig
import id.homebase.core.config.getStickerPermissionExtensionConfig
import id.homebase.core.config.mandatorySyncDrives
import id.homebase.core.moments.MomentsPreferences
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import id.homebase.core.ui.screens.nudge.PublicPageNudgeViewModel
import id.homebase.core.ui.screens.syncprompt.DriveSyncPromptViewModel
import id.homebase.photobase.backup.BackupDrive
import id.homebase.photobase.backup.BackupPauseReason
import id.homebase.photobase.backup.SignInResume
import id.homebase.api.client.drives.isMissingDriveKey
import kotlinx.coroutines.launch
import id.homebase.core.moments.services.MomentActionService
import id.homebase.core.moments.services.MomentCommentsService
import id.homebase.core.moments.services.MomentGroupService
import id.homebase.core.moments.services.MomentsDriveSource
import id.homebase.core.moments.services.MomentsFeedService
import id.homebase.core.moments.services.OldMomentsToPhotos
import id.homebase.core.moments.services.MomentsSource
import id.homebase.core.ui.screens.moments.ChatMomentsViewModel
import id.homebase.core.moments.services.MomentsPostSenderService
import id.homebase.core.moments.services.MomentsRecipientLookupService
import id.homebase.core.moments.services.MomentsVideoSession
import id.homebase.api.client.eventbus.EventBus
import id.homebase.core.feed.services.ChannelDefinitionService
import id.homebase.core.feed.services.ChannelPostQueryService
import id.homebase.core.feed.services.FeedPermissionService
import id.homebase.core.feed.services.FeedPostSenderService
import id.homebase.core.feed.services.FeedTimelineService
import id.homebase.core.feed.services.PeerCommentsDiskCache
import id.homebase.core.feed.services.PostCommentsService
import id.homebase.core.feed.services.PostReactionService
import id.homebase.api.reporting.ReportingUrlProvider
import id.homebase.core.ui.screens.feed.ArticleWebViewModel
import id.homebase.core.ui.screens.feed.KeptArticlePage
import id.homebase.core.ui.screens.feed.dropKeptFeedWebView
import id.homebase.core.ui.screens.feed.FeedTimelineViewModel
import id.homebase.core.ui.screens.feed.PostComposeShareFlowState
import id.homebase.core.ui.screens.feed.PostComposeViewModel
import id.homebase.core.ui.screens.feed.PostDetailViewModel
import id.homebase.core.ui.screens.feed.following.FollowGraph
import id.homebase.core.ui.screens.feed.following.FollowingViewModel
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.enqueued
import id.homebase.api.sync.database.KeyHeaderTransformQueue
import id.homebase.core.config.chatLabeledDrive
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.config.labeledDrives
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.moments.services.MomentsUserStateStore
import id.homebase.core.sync.DriveRegistry
import id.homebase.core.sync.RegistryDriveFileType
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppDrive
import id.homebase.chat.miniapp.MiniAppGrant
import id.homebase.core.config.PHOTOS_MINI_APP
import id.homebase.core.config.FILESYNC_MINI_APP
import id.homebase.core.config.VAULT_MINI_APP
import id.homebase.core.config.WEBDROP_MINI_APP
import id.homebase.core.config.EMAIL_MINI_APP
import id.homebase.core.ui.screens.vault.VaultInstall
import id.homebase.core.connections.ConnectRequestViewModel
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.image.ImageSize
import id.homebase.core.notifications.NotificationEntry
import id.homebase.core.notifications.NotificationMessageResolver
import id.homebase.core.notifications.NotificationService
import id.homebase.core.notifications.PendingNotificationTap
import id.homebase.core.notifications.WebPushService
import id.homebase.core.settings.UserPreferences
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.ShareConversationCacheWriter
import id.homebase.core.sync.BackgroundSyncOrchestrator
import id.homebase.core.ui.navigation.AppViewModel
import id.homebase.core.ui.screens.appearance.AppearanceSettingsViewModel
import id.homebase.core.ui.screens.desktop.DesktopViewModel
import id.homebase.core.updater.AppUpdates
import id.homebase.core.ui.screens.contactbook.enrollment.EnrollmentCandidatesViewModel
import id.homebase.core.ui.screens.devmenu.DeveloperMenuViewModel
import id.homebase.core.ui.screens.devmenu.scheduledpush.DeveloperScheduledPushTestViewModel
import id.homebase.core.ui.screens.help.HelpViewModel
import id.homebase.core.ui.screens.home.HomeViewModel
import id.homebase.core.ui.screens.loading.AppLoadingViewModel
import id.homebase.core.ui.screens.keyboard.KeyboardSettingsViewModel
import id.homebase.core.ui.screens.media.MediaSettingsViewModel
import id.homebase.core.ui.screens.moments.MomentDetailViewModel
import id.homebase.core.ui.screens.moments.MomentsFeedViewModel
import id.homebase.core.ui.screens.feed.settings.FeedSettingsViewModel
import id.homebase.core.ui.screens.settings.ChatSettingsViewModel
import id.homebase.core.ui.screens.filesync.settings.FilesyncSettingsViewModel
import id.homebase.core.ui.screens.notifications.NotificationSettingsViewModel
import id.homebase.core.ui.screens.profile.OwnerSessionAvatar
import id.homebase.core.ui.screens.profile.ProfileAvatarEditViewModel
import id.homebase.core.ui.screens.settings.SettingsViewModel
import id.homebase.core.ui.screens.defragmenter.DefragmenterViewModel
import id.homebase.core.ui.screens.defragmenter.service.DefragSource
import id.homebase.core.ui.screens.defragmenter.service.LiveDefragSource
import id.homebase.core.ui.screens.account.AccountSettingsViewModel
import id.homebase.core.ui.screens.storage.StorageSettingsViewModel
import id.homebase.core.upgrade.PendingUpgradeManager
import org.koin.core.module.Module
import org.koin.core.module.dsl.factoryOf
import org.koin.core.module.dsl.singleOf
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.dsl.onClose
import id.homebase.core.config.getLocationPermissionExtensionConfig
import id.homebase.core.config.getVaultPermissionExtensionConfig
import id.homebase.core.ui.screens.contactbook.CreateCircleViewModel
import id.homebase.core.ui.screens.contactbook.DefaultUserCircleBackend
import id.homebase.core.ui.screens.contactbook.ExtendPermissionCircleAccess
import id.homebase.core.ui.screens.contactbook.UserCircleBackend
import id.homebase.core.ui.screens.contactbook.UserCircleService
import id.homebase.core.config.getWebDropPermissionExtensionConfig
import id.homebase.core.config.getFilesyncPermissionExtensionConfig
import id.homebase.core.location.EmergencyCircleNotifier
import id.homebase.core.config.EMAIL_APP
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.FEED_MINI_APP
import id.homebase.core.config.CONTACTS_MINI_APP
import id.homebase.core.config.LOCATION_MINI_APP
import id.homebase.core.config.getFeedAppPermissionExtensionConfig
import id.homebase.core.config.getContactsAppPermissionExtensionConfig
import id.homebase.core.config.getProfileWritePermissionExtensionConfig
import id.homebase.core.config.CONTACTS_APP
import id.homebase.core.config.MINI_APPS
import id.homebase.core.config.contactsDrivesChatStillHolds
import id.homebase.core.config.VAULT_APP
import id.homebase.core.location.LocationEmergencyShares
import id.homebase.core.location.LocationAppPermissions
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppDrives
import id.homebase.api.youauth.ChatGrantTrim
import id.homebase.api.youauth.AppSession
import id.homebase.core.ui.screens.filesync.FilesyncSession
import id.homebase.core.location.GpsRequestReason
import id.homebase.core.location.PushLocationCapture
import id.homebase.core.location.LocationPreferences
import id.homebase.core.settings.DeveloperPreferences
import id.homebase.chat.moments.MomentStream
import id.homebase.core.location.tracking.LocationDeviceId
import id.homebase.core.location.tracking.DeviceSensors
import id.homebase.core.location.tracking.createDeviceSensors
import id.homebase.core.location.LocationService
import id.homebase.core.location.tracking.LocationFixRouter
import id.homebase.core.location.tracking.LocationPointStore
import id.homebase.core.location.tracking.createOneShotLocationProvider
import id.homebase.core.location.tracking.LocationTracker
import id.homebase.core.location.tracking.LocationTrackingCoordinator
import id.homebase.core.location.tracking.createLocationTracker
import id.homebase.core.ui.screens.location.LocationTrackUploaderService
import id.homebase.core.ui.screens.location.EmergencyContactPickerViewModel
import id.homebase.core.ui.screens.location.LocationViewModel
import id.homebase.core.ui.screens.location.PushCaptureUploader
import id.homebase.core.ui.screens.location.model.locationHourFileUid
import id.homebase.core.ui.screens.location.devices.FindDeviceViewModel
import id.homebase.core.ui.screens.location.devices.LocationDeviceDirectory
import id.homebase.core.ui.screens.location.history.LocationHistoryViewModel
import id.homebase.core.ui.screens.location.livelocation.LiveLocationViewModel
import id.homebase.core.ui.screens.location.share.ShareLocationViewModel
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.share.IncomingLinks
import id.homebase.core.share.ShareRouter
import id.homebase.core.session.IdentitySessionQualifier

// Each mini app's one sign-in and gate, shared by all its screens.
val FilesyncAppQualifier = named("filesyncApp")
val PhotosAppQualifier = named("photosApp")
val VaultAppQualifier = named("vaultApp")
val WebDropAppQualifier = named("webDropApp")
val EmailAppQualifier = named("emailApp")
val FeedAppQualifier = named("feedApp")
val ContactsAppQualifier = named("contactsApp")
val LocationAppQualifier = named("locationApp")
val PhoneFoldersQualifier = named("phoneFolders")
val MomentAlbumsQualifier = named("momentAlbums")

val StickerPermissionQualifier = named("stickerPermission")

val appModule = module {
    single { UserPreferences(get()) }
    singleOf(::AppUpdates)

    single<ProximityAudioRouter> { getProximityAudioRouter() }
    single<VoiceNotePlayback> {
        DefaultVoiceNotePlayback(player = get(), proximityRouter = get(), scope = get())
    }
    single { MomentsPreferences(get()) }
    singleOf(::MomentsPostSenderService)
    // User-state store mirrors DriveRegistry's wiring — narrow lambda deps for
    // the write path (DriveFileProvider.getFileHeaderByUid + DriveUploadProvider
    // for the MRU lane; OptimisticWriter + OutboxSync for the watermark lane) so
    // tests can swap in fakes.
    single {
        val files = get<id.homebase.api.client.drives.files.DriveFileProvider>()
        val uploader = get<id.homebase.api.client.drives.upload.DriveUploadProvider>()
        val optimisticWriter = get<OptimisticWriter>()
        val outboxSync = get<OutboxSync>()
        MomentsUserStateStore(
            credentialsManager = get(),
            databaseManager = get(),
            getFileHeaderByUid = { driveId, uniqueId ->
                files.getFileHeaderByUid(driveId, uniqueId)
            },
            uploadFile = { request -> uploader.uploadFile(request) },
            updateFileByUniqueId = { request -> uploader.updateFileByUniqueId(request) },
            stampLocalAppData = { uniqueId, content ->
                optimisticWriter.stampLocalAppDataContent(
                    driveId = momentsLabeledDrive.drive.alias,
                    uniqueId = uniqueId,
                    content = content,
                )
            },
            enqueueOutbox = { request -> outboxSync.enqueueLatest(request).enqueued },
            eventBus = get(),
            scope = get(),
        )
    }
    singleOf(::MomentsRecipientLookupService)
    singleOf(::MomentsFeedService)
    singleOf(::MomentsVideoSession)
    singleOf(::MomentCommentsService)
    singleOf(::MomentActionService)
    singleOf(::MomentsDriveSource)
    singleOf(::MomentGroupService)

    // Native Feed services. The contact page's follow lines are Feed's too.
    factory { feed().follows }
    single { FollowGraph(followProvider = get(), eventBus = get(), scope = get(), feed = feed().session) }
    single { FeedTimelineService(get(), get(), get(), get(), get<OptionalDriveActivation>().firstSync(FEED_APP)) }
    singleOf(::ChannelDefinitionService)
    single { feed().let { feed -> ChannelPostQueryService(get(), get(), feed.query, loadFeedSignIn = { feed.session.ready() }) } }
    singleOf(::FeedPostSenderService)
    single { PeerCommentsDiskCache(get<FileOperationsProvider>().getCacheDirectory()) }
    single { feed().let { feed -> PostCommentsService(get(), get(), get(), get(), get(), get(), get(), feed.query, get(), get(), get(), loadFeedSignIn = { feed.session.ready() }) } }
    single { feed().let { feed -> PostReactionService(feed.reactions, get(), get(), get(), loadFeedSignIn = { feed.session.ready() }) } }
    single { feed().let { feed -> FeedPermissionService(feed.grant, get(), get(), get(), loadFeedSignIn = { feed.session.ready() }, feedSignIn = feed.session.signIn) } }
    singleOf(::ReportingUrlProvider)

    single { VaultPreferences(get()) }
    single { EmailPreferences(get(), migrationScope = get()) }

    // Contact Book add-on (contact manager). Reads from the mandatory Contacts
    // drive; writes through the api-layer ContactsProvider. No optional-drive
    // activation — the drive is always mounted.
    single { ContactBookPreferences(get(), migrationScope = get()) }
    // Read+write contact source of truth lives in homebase-api (ContactRepository); the contact
    // book consumes it directly. No core-side stream/service wrapper.
    // User overrides of profile-synced fields (bulk app-data tier), shared by list + detail.
    single { ContactOverrideStore(get(), get(), get()) }

    // region Location add-on
    single { LocationPreferences(get()) }
    single { DeveloperPreferences(get()) }
    single { RecipientSeals(get<ContactKeys>()) { get<DeveloperPreferences>().sealChatSends.value } }
    single { LocationDeviceId() }
    single<DeviceSensors> { createDeviceSensors() }
    single { LocationPointStore(databaseManager = get(), deviceSensors = get()) }
    // The single routing seam (#835): every capture path submits here. It owns the persist-vs-relay
    // decision so the policy is greppable in one place instead of smeared across store + DI + share.
    single {
        LocationFixRouter(
            store = get(),
            // The only place (besides the coordinator's acquire gate) that reads the history flag:
            // persist iff history on; a live share's fixes relay but aren't recorded (#823).
            allowHistory = { get<LocationPreferences>().allowLocationHistory.value },
            // History: persist + drain to hour files (rate-gated). Lazy get() avoids the
            // construction-time cycle; runs only when history is on. The reason is log-only
            // context (#988): push-triggered flushes log their skip-gates at Info.
            persistAsHistory = { points, reason ->
                get<LocationPointStore>().persistHistory(points)
                get<LocationTrackUploaderService>().flushIfDue(reason)
            },
            // Live: relay the latest fix. Rides this same background-capable seam (NOT a UI Flow) so
            // it fires on cold-woken background points; self-gates on the share roster.
            relayLatest = { point -> get<LiveLocationShareService>().relayLatest(point) },
        )
    }
    single {
        LiveLocationShareService(
            relay = { channelKey, recipients, blob -> get<LiveRelayProvider>().relay(channelKey, recipients, blob, wakeCause = "live-share-send") },
            locationPointStore = get(),
            databaseManager = get(),
            // The coordinator is the single owner of the GPS tracker; the share service only declares
            // that it needs GPS and pokes the coordinator to re-evaluate.
            onLiveShareChanged = { get<LocationTrackingCoordinator>().refreshGpsHold() },
        )
    }
    single { LiveLocationReceiveStore(eventBus = get(), scope = get()) }
    // One CallController per identity behind CallService; a null engineFactory (unsupported platform) hides every call entry point. The fake engine/loopback live only in the Call lab.
    single {
        CallService(
            credentialsManager = get(),
            eventBus = get(),
            relay = { channelKey, recipients, blob, push -> get<LiveRelayProvider>().relay(channelKey, recipients, blob, push, wakeCause = null) },
            engineFactory = platformCallEngineFactory(),
            iceServers = CallIceServerSource({ peer -> get<IceServersProvider>().iceServers(peer) }, get<StunUrlStore>().urls)::forCall,
            scope = get(),
            onCallActiveChanged = { active ->
                get<AuthConnectionCoordinator>().run { if (active) holdWebSocket(CALL_WS_HOLD) else releaseWebSocket(CALL_WS_HOLD) }
            },
            recordEvent = { peer, event -> recordCallEvent(get(), get(), peer, event) },
            ringback = platformRingbackTone(),
            networkMonitor = get(),
        )
    }
    single { CallsPreferences(get()) }
    single {
        CallHistoryService(
            credentialsManager = get(),
            dbm = get(),
            eventBus = get(),
            conversations = get(),
            preferences = get(),
            scope = get(),
            conversationsReady = get<ConversationStream>().conversations.map { it.dataReady },
        )
    }
    single { EmergencyLocateStore(eventBus = get(), scope = get()) }
    single { EmergencyLocateService(get<AppClients>().of(LOCATION_APP.slug).temporal, store = get(), emergencyShares = get()) }
    // Readiness gate for "Share live location": activated add-on + location permission, so the chat
    // layer can prompt to set up location instead of starting a share that captures nothing.
    single<LiveShareReadiness> {
        val activation = get<OptionalDriveActivation>()
        LiveShareReadiness {
            activation.isActivated(locationLabeledDrive) &&
                isLocationPermissionGranted()
        }
    }
    single<LocationTracker> { createLocationTracker(get<LocationFixRouter>()) }
    single {
        LocationTrackUploaderService(
            uploadService = get(),
            fileOperationsProvider = get(),
            appDrives = get(),
            databaseManager = get(),
            credentialsManager = get(),
            eventBus = get(),
            deviceId = get(),
            optionalDriveActivation = get(),
            scope = get(),
            // Battery saver: defer background uploads (but a foregrounded user, or a >24h
            // un-uploaded backlog, still uploads). #878 follow-up.
            powerSaveMode = { get<DeviceSensors>().isPowerSaveMode() },
            isAppForeground = { get<LocationTrackingCoordinator>().isForeground },
            // Drain even without the websocket (#987): background wakes (push, PendingIntent
            // batch, SLC relaunch) never flip OutboxSync online, so the normal enqueue kick
            // declines and the hour-file would strand until the next foreground connect.
            drainNow = { get<OutboxSync>().send(force = true) },
            emergencyShares = get(),
        )
    }
    single {
        // Location's own sign-in: the one an emergency wake has ready.
        val keys = ContactKeys(get(), get<AppClients>().of(LOCATION_APP.slug).session.credentials, get())
        LocationEmergencyShares(get(), get(), get(), keys, get<PrivateDriveOptIn>().signedInAgain)
    }
    single { LocationAppPermissions(get(), get()) }
    single {
        LocationTrackingCoordinator(
            preferences = get(),
            tracker = get(),
            scope = get(),
        ).apply {
            // The uploader lives in homebase-core; the coordinator (homebase-common)
            // reaches it through this seam only.
            onFlushDue = { get<LocationTrackUploaderService>().flushIfDue() }
            // Lets the coordinator keep GPS armed for an active live-location share (incl. across a
            // cold start / iOS relaunch) without referencing homebase-chat.
            liveShareActive = { get<LiveLocationShareService>().hasLiveShare() }
            // Force a fresh fix on app-open when stale (#878). Goes through the gated
            // forceCaptureIfTracking() — the single entry for automatic triggers — so the
            // "only when a persistent consumer wants GPS" decision lives in one place (the
            // coordinator's own isCaptureWanted() pre-check just avoids launching when not wanted).
            onForegroundEntry = { get<LocationService>().forceCaptureIfTracking(GpsRequestReason.AppForeground) }
        }
    }
    // The single public entry point for "this device's location" — composes coordinator (acquire) +
    // router (route) + store/permission (access). One-shot fixes route through the router too.
    // The one-shot provider is constructed HERE (not a standalone single) so nothing can inject it
    // directly and bypass getCurrentGps's routing — every fetched fix is guaranteed to be routed.
    single {
        LocationService(
            coordinator = get(),
            router = get(),
            pointStore = get(),
            preferences = get(),
            oneShot = createOneShotLocationProvider(),
            scope = get(),
            // Battery saver: on-demand fixes go cache-only (no radio). #878 follow-up.
            powerSaveMode = { get<DeviceSensors>().isPowerSaveMode() },
        )
    }
    // Push-wake capture+upload orchestrator (#987): gated capture, then a bounded forced
    // outbox drain with row-verified confirmation, so the hour-file lands during the wake.
    // Interface lives in homebase-common (NotificationEntry injects it); lambda seams keep
    // the orchestration testable and mirror the persistAsHistory wiring style.
    single<PushLocationCapture> {
        PushCaptureUploader(
            capture = { get<LocationService>().forceCaptureIfTracking(GpsRequestReason.PushReceived) },
            pendingRow = { uid ->
                get<OutboxSync>().pendingUploadType(locationLabeledDrive.drive.alias, uid) != null
            },
            drain = { get<OutboxSync>().send(force = true) },
            events = get<EventBus>().events,
            locationDriveId = locationLabeledDrive.drive.alias,
            hourUid = { hourStart -> locationHourFileUid(get<LocationDeviceId>().value, hourStart) },
        )
    }
    // endregion

    // DriveRegistry reads/writes a cross-device list of optional drives from the user's
    // Chat drive. See id.homebase.core.sync.DriveRegistry for the storage model.
    single {
        val uploader = get<id.homebase.api.client.drives.upload.DriveUploadProvider>()
        val files = get<id.homebase.api.client.drives.files.DriveFileProvider>()
        DriveRegistry(
            credentialsManager = get(),
            databaseManager = get(),
            getFileHeaderByUid = { driveId, uniqueId ->
                files.getFileHeaderByUid(
                    driveId,
                    uniqueId
                )
            },
            uploadFile = { request -> uploader.uploadFile(request) },
            updateFileByUniqueId = { request -> uploader.updateFileByUniqueId(request) },
            eventBus = get(),
            findFileHeaderByUid = { driveId, uniqueId -> files.getFileHeaderByUid(driveId, uniqueId, identityNotFoundOnly = true) },
        )
    }

    // Mandatory drives (chat, contacts) are baked into the constructor as an invariant
    // of the sync engine. Optional drives from the cross-device registry are mounted
    // dynamically by AuthConnectionCoordinator after authentication, because reading
    // the registry requires active credentials (not available at Koin time).
    single {
        val appDrives = lazy { get<AppDrives>() }
        DriveSyncManager(
            get(), get(), get(), get(), get(),
            mandatoryDrives = mandatorySyncDrives.associate { it.drive.alias to it.label },
            // Windowed fresh sync (#1223): first login pulls only the last 14 days of
            // chat plus the FULL conversation list (initialQueries); older history is
            // reachable per conversation via ChatMessageStream.loadOlderMessagesFromServer
            // (the "Load more" row at the top of a conversation).
            driveSyncPolicies = mapOf(
                SystemDriveConstants.chatDrive.alias to DriveSyncPolicy(
                    fullSyncWindow = 14.days,
                    initialQueries = listOf(
                        FileQueryParams(fileType = listOf(ChatProtocol.ConversationFileType)),
                        FileQueryParams(fileType = listOf(RegistryDriveFileType)),
                    ),
                ),
            ),
            // Chat is the landing screen (and web's first paint): first claim on the greedy budget.
            // Feed, Moments and Photos are large and not visible on first paint: after every small drive.
            collectionHead = listOf(chatLabeledDrive.drive.alias),
            collectionTail = listOf(
                feedLabeledDrive.drive.alias,
                momentsLabeledDrive.drive.alias,
                photosLabeledDrive.drive.alias,
            ),
            // Resolved on first use: AppDrives' sign-ins come from the auth flow, built after this.
            appQuery = { drive -> appDrives.value.appOf(drive)?.query },
            appSignedIn = { drive -> appDrives.value.appOf(drive)?.session?.signedIn != false },
            loadAppSignIns = { appDrives.value.load() },
            syncedOnceOpened = if (isWeb()) drivesSyncedOnceOpened else emptySet(),
        )
    }

    // Shared activation primitive for optional add-on drives (Vault, Moments, Location,
    // Stickers) — see OptionalDriveActivation.
    single { OptionalDriveActivation(get(), get(), get()) }

    single { AppClients(get<YouAuthFlowManager>(), get(), get(), get()) }
    single { get<AppClients>().drives }
    single<CredentialsManager>(ContactsCredentials) {
        // Reads a stored sign-in a locked start couldn't yet, as Feed's calls do.
        contacts().session.let { session -> object : CredentialsManager() { override suspend fun getActiveCredentials() = session.readyCredentials() } }
    }
    single { ChatGrantTrim(get(), get(), keep = contactsDrivesChatStillHolds()) }

    // Bound here rather than in homebase-api's ApiModule because the logout hook
    // needs platform singletons (Coil ImageLoader, FileOperationsProvider) that
    // don't exist at the homebase-api layer. The hook clears every cache that
    // outlives the identity:
    //   - Coil in-memory image cache: avatars and thumbnails decoded for the
    //     outgoing user must not leak to the next login on the same machine.
    //   - Orphan coil3_disk_cache directory: our ImageLoader sets diskCache(null),
    //     but if a regression ever re-enables it, or a prior install populated
    //     it, we want logout to clean it up. Matches StorageSettingsViewModel's
    //     "Clear caches" button behaviour.
    // DriveFileProviderCached and PublicProfileProviderCached already delete
    // their encrypted disk directories in their own clearCaches(), which
    // YouAuthFlowManager.logout() invokes immediately before this hook.
    single {
        val imageLoader: ImageLoader = get()
        val homebaseImageLoader: HomebaseImageLoader = get()
        val fileOps: FileOperationsProvider = get()
        val pendingUpgradeManager: PendingUpgradeManager = get()
        val storageQuota: StorageQuota = get()
        YouAuthFlowManager(
            driveSyncManager = get(),
            credentialsManager = get(),
            httpClient = get(),
            driveFileProviderCached = get(),
            contactInfo = get(),
            alsoApps = MINI_APPS.map { AppSession(it.app) },
            readOldSignIns = FilesyncSession::readOld,
            removeOldSignIns = FilesyncSession::removeOld,
            beforeLogout = { hasSession ->
                get<FolderImport>().reset()
                get<PhotoBackupEntry>().onBeforeLogout(hasSession)
                // Not on sign-in: a cold start from the share sheet routes the share before sign-in finishes.
                get<WebDropShareFlowState>().clear()
                get<FilesyncShareFlowState>().clear()
                get<VaultShareFlowState>().clear()
                get<MomentShareFlowState>().clear()
            },
            clearPlatformCaches = {
                get<CardTileStore>().clear()
                // Logout sweep. In dry-run for the broader cleanup; the orphan
                // coil3_disk_cache is actually deleted by CacheSweeper now — that absorbs
                // the role the standalone safeDeleteRecursively("coil3_disk_cache") line
                // used to play here.
                runCatching {
                    CacheSweeper.sweepAll(CacheAudit.audit(fileOps.getCacheDirectory()))
                }.onFailure {
                    Logger.w(tag = "YouAuthFlowManager", throwable = it) {
                        "logout cache sweep failed"
                    }
                }
                // The durable outbox staging dir (#842) sits OUTSIDE cacheDir, so the
                // sweep above can't reach it — wipe it explicitly. Pairs with the
                // outbox-table wipe (driveSyncManager.clearStorage()): rows and staged
                // payloads leave together.
                runCatching {
                    wipeOutboxStaging(fileOps.getOutboxStagingDirectory())
                }.onFailure {
                    Logger.w(tag = "YouAuthFlowManager", throwable = it) {
                        "logout outbox-staging wipe failed"
                    }
                }
                runCatching { imageLoader.memoryCache?.clear() }
                    .onFailure {
                        Logger.w(tag = "YouAuthFlowManager", throwable = it) {
                            "coil memory cache clear failed on logout"
                        }
                    }
                // Decrypted full-payload bytes must not survive the outgoing
                // identity either — same rationale as the Coil clear above.
                runCatching { homebaseImageLoader.clearMemoryCacheAsync() }
                    .onFailure {
                        Logger.w(tag = "YouAuthFlowManager", throwable = it) {
                            "full-payload cache clear failed on logout"
                        }
                    }
                pendingUpgradeManager.reset()
                // A singleton, and a failed refresh keeps what it had: the next identity must not see this one's plan.
                storageQuota.reset()
            },
        )
    }

    // Lifetime of the per-identity object graph. App-lifetime itself (it outlives any one
    // session — it is what opens and closes them), but everything it hands out is not.
    single { IdentitySessionScope(getKoin()) }

    // Per-identity object graph. Destroyed on logout (IdentitySessionScope.close), so nothing
    // here can serve one identity's state to the next.
    //
    // ViewModels live here alongside the services they consume, not at root. A definition can
    // only reach identity-scoped dependencies if the definition itself is in the scope — Koin
    // rebinds the resolution context to root on linked-scope fallback, so a root-registered
    // ViewModel injecting a scoped service fails at runtime. ScopeResolutionMechanicsTest pins
    // that behaviour; IdentityScopeProvider is what makes koinViewModel() resolve from here.
    scope(IdentitySessionQualifier) {
        scoped { PostComposeShareFlowState(get()) }.onClose { it?.clear() }
        scoped { KeptArticlePage() }.onClose { dropKeptFeedWebView() }
        viewModelOf(::DriveSyncPromptViewModel)
        viewModelOf(::PublicPageNudgeViewModel)
    }

    single {
        OwnerAvatarStatus(
            connection = get<AuthConnectionCoordinator>().connectionState.map { it.toConnectionStatus() },
            events = get<EventBus>().events,
            scope = get(),
        )
    }

    single {
        AuthConnectionCoordinator(
            credentialsManager = get(),
            ownerSessionRepository = get(),
            youAuthFlowManager = get(),
            driveSyncManager = get(),
            outboxSync = get(),
            eventBus = get(),
            databaseManager = get(),
            driveRegistry = get(),
            peerWebSocketManager = get(),
            identitySession = get(),
            // Start headless only where the OS can cold-wake us in the background
            // (Android/iOS). Desktop/Web report false → start in foreground mode so
            // a missing promoteToForeground() can't hang the app on "syncing".
            startsHeadless = get<PlatformInfo>().supportsBackgroundWake,
            // #1108: close the notify WS while backgrounded on platforms that have an FCM/APNs +
            // background-worker HTTP fallback (Android/iOS). Desktop/Web (false) keep the WS, as they
            // have no push path. Same capability that governs headless cold-wake.
            backgroundSyncViaPush = get<PlatformInfo>().supportsBackgroundWake,
            appDrives = get(),
            onPostAuthenticated = {
                // First: a reset below that throws must not leave the server without this device's token.
                get<NotificationService>().registerCurrentToken()
                // Live Relay receive store: resolve it FIRST and independent of the other services
                // so its app-lifetime init{} collector is guaranteed up — a throw in a later
                // location reset() below can't prevent the consumer from existing when relay packets
                // arrive (bug #824). We deliberately do NOT clear it here: clearing on this (auth)
                // coroutine raced the server's flush-on-connect populating it on the collector
                // coroutine, wiping a just-received peer at cold reopen (#1072). Logout clears it
                // in-stream via SessionEnded, so no clear is needed on this path.
                get<LiveLocationReceiveStore>()
                // Arm the last-known-good server-IP capture bridge (its init sets the global
                // registry the Android and desktop OkHttp EventListener forwards validated connects to).
                get<ServerIpCapture>()
                // Emergency-retrieved peer location history is memory-only and per-identity —
                // clear any prior identity's retrievals (same in-stream SessionEnded backstop).
                get<EmergencyLocateStore>().reset()

                // Self-heal crash-orphaned encrypted payload temps. Two dirs (#842):
                // the durable staging dir (outside cacheDir, invisible to the
                // CacheSweeper — this reap is its only safety net) and the legacy
                // <cacheDir>/outbox-temp (KEEP-protected; still referenced by outbox
                // rows enqueued before the app update — drains itself, then only this
                // reap empties leftovers). Fire-and-forget.
                get<OutboxSync>().scheduleIdleOutboxTempReap(
                    get<FileOperationsProvider>().getOutboxStagingDirectory()
                )
                get<OutboxSync>().scheduleIdleOutboxTempReap(
                    get<FileOperationsProvider>().getCacheDirectory().trimEnd('/') +
                        "/" + CacheAudit.OUTBOX_TEMP_DIR_NAME
                )

                // Preload conversations and contacts from local DB while navigation
                // and Compose composition are still in progress, saving ~800ms.
                val conversationStream = get<ConversationStream>()
                conversationStream.reset()
                conversationStream.start()
                get<ContactService>().start()
                get<CallHistoryService>()
                // MRU store before lookup: lookup's combine() reads
                // mruStore.stableKeys, and started-first means the cold-load
                // emits before the lookup builds its first list.
                get<MomentsUserStateStore>().start()
                get<MomentsRecipientLookupService>().start()
                get<MomentsFeedService>().start()
                get<MomentGroupService>().start()
                // Notify peers when our emergency-location circle membership changes (grant/revoke).
                get<EmergencyCircleNotifier>().start()
                get<FilesyncShareUpkeep>().start()

                get<FeedTimelineService>().reset()
                get<PostCommentsService>().reset()
                // Permissions are per-identity: a re-login must not reuse the previous user's security context.
                get<FeedPermissionService>().reset()
                get<FeedTimelineService>().start()

                // An event collector with no UI referent, so nothing else constructs it. Resolved
                // here and NOT createdAtStart: Koin starts before the database (AppStartup).
                get<ChatMediaAutoSaveService>()
                get<MomentPhotoCopyService>().start()
                get<OldMomentsToPhotos>().start()
                // Likewise: it takes the sealed key headers files arrive with, so it's in place before the first sync.
                get<KeyHeaderTransformQueue>()
                // Likewise: it takes in friends' keys files as they sync, so a send seals with no network.
                get<ContactKeys>()

                // Let ChatMessageStream skip messages for left conversations
                get<ChatMessageStream>().isConversationLeft = { conversationId ->
                    conversationStream.getConversationById(conversationId)
                        ?.conversationState.let { it == ConversationState.Left || it == ConversationState.Removed }
                }

                // region Recovery: missing or deleted conversation file
                val conversationService = get<ConversationService>()
                conversationStream.onRecoverConversation = { conversationId, originalAuthor ->
                    conversationService.recoverConversation(conversationId, originalAuthor)
                }
                // endregion

                // region Heal group: incoming GroupHealRequested status
                val groupHealService = get<GroupHealService>()
                conversationStream.onIncomingHealRequest = { status, sender, messageFile ->
                    groupHealService.handleIncomingHealRequest(status, sender, messageFile)
                }
                // endregion

                // region Emergency contact: incoming designation / revocation status messages.
                // A peer adding us to (designation) or removing us from (revocation) their emergency
                // circle posts us a status; the receive service records/clears our can-locate flag for
                // them and consumes the message so a re-delivery can't re-apply stale state.
                val emergencyContactReceive = get<EmergencyContactReceiveService>()
                conversationStream.onEmergencyContactDesignated = { sender, file ->
                    emergencyContactReceive.onDesignated(sender, file)
                }
                conversationStream.onEmergencyContactRevoked = { sender, file ->
                    emergencyContactReceive.onRevoked(sender, file)
                }
                get<EmergencyContactService>().apply { reset(); start(); sweepAfterLogin() }
                // endregion

                // region Auto-unarchive: incoming message for archived conversation
                conversationStream.onUnarchiveConversation = { conversationId ->
                    conversationService.unarchiveConversation(conversationId)
                }
                // endregion

                get<VaultPreferences>().reset()
                get<EmailPreferences>().reset()
            get<EmailStream>().apply { reset(); start() }
                get<VaultStream>().apply { reset(); start() }
                get<WebDropStream>().apply { reset(); start() }
                get<FilesyncPreferences>().reset()
                get<FeedPreferences>().reset()
                get<MomentsPreferences>().reset()
                get<DeveloperPreferences>().reload()
                get<PhotoBackupEntry>().onPostAuthenticated()
                get<PhotobasePreferences>().reset()
                // Contact Book: re-seed prefs + reload the contact list for the new
                // identity (singletons survive logout — clear stale in-memory state).
                get<ContactBookPreferences>().reset()
                get<CardPreferences>().reset()
                get<CardRepository>().reset()
                get<ContactRepository>().apply { reset(); start() }
                // Hydrate the saved-stickers tray for the new identity (mirror Vault).
                get<id.homebase.chat.services.sticker.StickerStream>().apply { reset(); start() }

                // Location add-on: re-seed prefs from the (possibly wiped) DB,
                // clear in-memory capture state, restart the flusher's outbox
                // observer + retention sweep, and stop the tracker if the wipe
                // turned the master switch off. Order matters: prefs first.
                get<LocationPreferences>().reset()
                get<LocationPointStore>().reset()
                get<LocationTrackUploaderService>().apply { reset(); start() }
                // Live Relay debug-flow: re-seed the live-share roster from this identity's DB FIRST
                // (it must survive app open/kill until expiry), so the coordinator's reset() below sees
                // the right GPS hold. reset() pokes the coordinator via refreshGpsHold().
                get<LiveLocationShareService>().reset()
                get<LocationTrackingCoordinator>().reset()
            },
            // #1109: attribute a background window to the active location profile in the
            // BgTrace transition line. Lambda keeps the auth layer decoupled from the location module.
            locationProfileLabel = { get<LocationTrackingCoordinator>().currentProfileLabel() },
        )
    }
    single<StateFlow<Boolean>>(ServerOnlineQualifier) { get<AuthConnectionCoordinator>().isOnline }
    single {
        BackgroundSyncOrchestrator(
            credentialsManager = get(),
            driveSyncManager = get(),
            driveFileHttpProvider = get(),
            authConnectionCoordinator = get(),
            // Narrow seam — pass the StateFlow, not the whole YouAuthFlowManager.
            // See BackgroundSyncOrchestrator's class kdoc.
            authState = get<id.homebase.api.youauth.YouAuthFlowManager>().authState,
        )
    }

    factoryOf(::PayloadBundleEncryptionService) bind PayloadBundleEncryptor::class
    single { LocalAppDataLocks() }
    factoryOf(::OptimisticWriter)
    // Adapts chat's OptimisticWriter onto the upload pipeline's OptimisticLocalWriter port, so
    // the shared UploadService writes optimistic rows without homebase-upload depending on chat.
    single<OptimisticLocalWriter> { OptimisticWriterPort(get()) }
    // The one shared, feature-agnostic upload pipeline (#844 Deliverable B).
    // Not singleOf: a constructor reference would ask Koin for the defaulted window factory.
    single { UploadService(get(), get(), get(), get()) }
    // Shared optimistic-send cache seeder — used by Chat, Moments, Vault, Stickers
    // so a just-sent image shows its sharp thumbnail through "finalizing".
    singleOf(::PayloadCacheSeeder)

    singleOf(::ShareConversationCacheWriter)
    singleOf(::ShareContentProcessor)
    // Lets chat's descriptor share path normalize a vCard through ContactFieldValidation, which
    // lives here — homebase-chat must not depend on homebase-core.
    single<VCardDescriptorFactory> { VCardDescriptorFactory(ContactCardImport::toDescriptor) }
    singleOf(::LocalAttachmentContextStore)

    singleOf(::ConnectionCacheRepository)
    single {
        ConnectionService(
            provider = get(),
            eventBus = get(),
            scope = get(),
            cache = get(),
            appOf = get<AppClients>()::find,
        )
    }
    singleOf(::EmergencyCircleNotifier)
    single {
        EmergencyContactService(
            contactRepository = get(),
            // Emergency reads go with the Location app's own token.
            temporalRead = get<AppClients>().of(LOCATION_APP.slug).temporal,
            authConnectionCoordinator = get(),
            credentialsManager = get(),
            scope = get(),
        )
    }
    singleOf(::EmergencyContactReceiveService)
    singleOf(::ContactService)
    singleOf(::ConversationStream) bind ConversationLoader::class
    single<id.homebase.chat.services.convo.ConversationParticipantLookup> { get<ConversationStream>() }
    // Manual `single` (not `singleOf(::ConversationService)`) because the
    // ctor carries a `lastReadDebounceMs: Long = 1_000L` test affordance
    // that Koin's reflective binder would try to resolve as a Long
    // singleton (`NoDefinitionFoundException` at app startup). Spelling
    // the injections out lets the Long default through.
    single {
        val driveFiles = get<id.homebase.api.client.drives.files.DriveFileProvider>()
        ConversationService(
            credentialsManager = get(),
            payloadBundleEncryptionService = get(),
            uploadService = get(),
            dbm = get(),
            introductionProvider = get(),
            scope = get(),
            outboxSync = get(),
            chatMessageSenderService = get(),
            optimisticWriter = get(),
            conversationStream = get(),
            participantLookup = get(),
            driveSyncManager = get(),
            resendBytes = get<PayloadReader>().resendSource(),
            fileOperationsProvider = get(),
            serverConversationHeader = { uniqueId ->
                driveFiles.getFileHeaderByUid(chatTargetDrive.alias, uniqueId)
            },
        )
    }
    single<LocalLastReadUpdater> { get<ConversationService>() }
    single<GroupHealConversationOps> { get<ConversationService>() }
    singleOf(::GroupHealService)
    // One-shot bus for post-create introduction preflight: CreateConversationGroupViewModel
    // emits after successful group creation, ConversationListViewModel collects and
    // surfaces the IntroducePreflight dialog if any recipient is non-Ready.
    singleOf(::PostCreateIntroductionPreflightBus)
    singleOf(::ChatServerHistory)
    single {
        val ownerSession: OwnerSessionRepository = get()
        ChatMessageStream(
            credentialsManager = get(),
            contactService = get(),
            ownerDisplayName = { ownerSession.user.value?.ownName },
            dbm = get(),
            eventBus = get(),
            scope = get(),
            driveFileProvider = get(),
            payloadReader = get(),
            optimisticWriter = get(),
            serverHistory = get(),
            // #887: lazy get<> keeps the ActionService -> MessageLookup -> ChatMessageStream cycle broken.
            pinMessage = { messageId, dependencyUniqueId ->
                get<ChatMessageActionService>().pinMessage(messageId, dependencyUniqueId)
            },
            surfacedListeners = listOf(
                SurfacedListener { messages -> get<AgentUiTreeLoader>().warm(messages) },
                SurfacedListener { messages ->
                    get<ViewOnceActions>().sweep(messages, Clock.System.now().toEpochMilliseconds())
                },
            ),
        )
    }
    single<MessageLookup> { get<ChatMessageStream>() }
    singleOf(::MomentStream)
    singleOf(::ChatMediaAutoSaveService)
    single { MomentPhotoCopyService(getOrNull(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }
    singleOf(::MomentShareService)
    singleOf(::ChatRecipients)
    singleOf(::ProfileCardSender)
    viewModel {
        MomentShareViewModel(
            // Resolved on use: the app's root holds one of these from its first frame.
            recipients = flow { emitAll(get<ChatRecipients>().groups(RecipientOrder.RecentChats)) },
            send = { recipient, description, files -> get<MomentShareService>().share(recipient, description, files) },
            scope = get(),
        )
    }
    singleOf(::ShareSuggestionDonor)
    singleOf(::ChatMessageSenderService) bind StatusMessageSender::class
    singleOf(::HomebaseImageLoader)
    factoryOf(::DefaultProfileCardSource) bind ProfileCardSource::class
    single { CardTileStore(get<FileOperationsProvider>().getCacheDirectory()) }
    factoryOf(::DriveCardPhotoStore) bind CardPhotoStore::class
    singleOf(::CardPreferences)
    single { CardRepository(ProfileRepositoryCardStore(get())) }
    single { CardTapShare(get<DeveloperPreferences>(), get<CardPreferences>(), get<OwnerSessionRepository>()) }
    singleOf(::ChatMessageActionService)
    single { ViewOnceActions(get(), get()) }
    single {
        val reader = get<PayloadReader>()
        AgentUiTreeLoader(
            fetch = { fileId, keyHeader, version ->
                reader.bytes(PayloadLocation.Own(chatTargetDrive.alias, fileId), ChatProtocol.PAYLOAD_KEY_AGENT_UI, keyHeader, version = version)?.bytes
            },
            scope = get(),
            events = get(),
        )
    }
    single {
        ViewOncePayloadLoader(
            driveFileProvider = get(),
            payloadReader = get(),
            fileOps = get(),
            tempDir = { get<FileOperationsProvider>().scratchDir(AppCacheDirs.VIEW_ONCE) },
            evictLocalImage = { path -> get<ImageLoader>().evictMemoryFor(path) },
        ) { driveId, fileId -> get<HomebaseImageLoader>().evictFile(driveId, fileId) }
    }
    singleOf(::DiceRollPreferences)
    singleOf(::EventReminderPreferences)
    // Explicit `single` (not `singleOf`) — the ctor's `now` clock arg is an intentional Kotlin
    // default the container can't resolve reflectively.
    single { EventReminderService(get(), get()) }
    // singleOf(::PendingNotificationTap) would force Koin to resolve every
    // constructor parameter from the container — including the Duration TTL
    // and the CoroutineScope, which are intentionally Kotlin-default args.
    // Use the explicit lambda form so the defaults take effect.
    single { PendingNotificationTap() }
    // Explicit `single` (not `singleOf`) because the ctor takes a
    // `StateFlow<YouAuthState>` seam that Koin can't resolve reflectively.
    // Same narrow-seam pattern as BackgroundSyncOrchestrator above.
    single {
        NotificationService(
            api = get(),
            scope = get(),
            contactInfo = get(),
            userPreferences = get(),
            credentialsManager = get(),
            pendingNotificationTap = get(),
            notificationBackend = get(),
            eventBus = get(),
            authState = get<id.homebase.api.youauth.YouAuthFlowManager>().authState,
            messageResolver = get(),
            replacedSignIns = get<id.homebase.api.youauth.YouAuthFlowManager>().replacedSignIns,
            httpClient = get(),
        )
    }
    single { ShareRouter(get<NotificationService>(), get(), get(), get(), get(), get(), get<FeedPreferences>().iconVisible, get(), get()) }
    single { IncomingLinks(get<NotificationService>(), get(), get()) }
    single<NotificationMessageResolver> {
        ChatNotificationMessageResolver(
            messageLookup = get<MessageLookup>(),
            conversation = { id ->
                get<ConversationStream>().getConversationById(id)
                    ?: get<ConversationService>().getConversation(id)
            },
            loadImage = { data -> get<HomebaseImageLoader>().loadThumbnail(data, ImageSize.THUMB_MEDIUM)?.bytes },
        )
    }
    singleOf(::NotificationEntry)
    singleOf(::WebPushService)
    single {
        val upgradeProvider = get<IdentityUpgradeProvider>()
        PendingUpgradeManager(
            credentialsManager = get(),
            checkUpgradeStatus = { upgradeProvider.checkUpgradeStatus() },
            dataUpgradeReturnUrl = ::dataUpgradeReturnUrl,
        )
    }
    single { ConnectionRequestService(get(), get(), get(), get(), get(), get(), contacts().session.signIn) }
    single<NotificationActions> { ChatNotificationActions(get(), get(), get(), get()) }
    singleOf(::NotificationActionBridge)
    single { VaultStream(get(), get(), get(), get(), get<OptionalDriveActivation>().firstSync(VAULT_APP)) }
    singleOf(::VaultService)
    singleOf(::VaultUploaderService)
    singleOf(::InAppShare) bind VaultFileSaver::class

    single { WebDropStream(get(), get(), get(), get(), get<OptionalDriveActivation>().firstSync(WEBDROP_APP)) }
    single { FilesyncPreferences(get()) }
    single { FeedPreferences(get()) }
    single { photoBackupController() }
    single { PhotoBackupEntry { get<PhotoBackupController>() } }
    single { photoDrops() }
    single { folderImport() }
    single<PhotoBackupTrigger> { PhotoBackupTrigger { remaining, isBackupPush -> get<PhotoBackupEntry>().onWake(remaining, isBackupPush) } }
    single { PhotobasePreferences(get()) }
    // Far bigger than chat's 300 MB because it holds a library: at Small's measured 14-20 KB
    // (OPTIMIZE.md), about 50,000 photos. Web's cache lives in memory and doesn't survive a reload.
    single {
        DedicatedThumbCache(
            PhotobaseProtocol.DriveAlias,
            maxSizeBytes = (if (isWeb()) 100L else 1024L) * 1024L * 1024L,
            statsId = "drive_photo_thumbnails",
            // A grid flung past would otherwise queue ahead of the tiles it stops on.
            cancelWhenUnwatched = true,
        )
    }
    single {
        val changes = get<EventBus>().events.newPhotoRecords()
        PhotoGalleries(get<kotlinx.coroutines.CoroutineScope>()) { gallery, scope ->
            val store = photoGalleryStore(get(), get(), gallery)
            OpenGallery(store, photoDayIndex(store, changes, scope))
        }
    }
    single { get<PhotoGalleries>().of(PhotoGallery.Library).store }
    single { filesync().let { FilesyncRepository(it.query, get(), get(), it.files, it.session.credentials) } }
    single { FilesyncUploader(filesync().uploads, get()) }
    single { filesync().let { FilesyncDiscussions(it.reactions, it.query, it.uploads, it.session.credentials) } }
    single { CircleShareKeyProvider(get(), get()) }
    // Other identities' drives and Chat's connections stay on Chat's sign-in; Drive's own drive is on Drive's.
    single { FilesyncSharing(filesync(), get(), get(), get(), get()) }
    single { FilesyncShareMessages(get(), get()) }
    single { FilesyncShareUpkeep(get(), get<AuthConnectionCoordinator>().isOnline, get(), get()) }
    single { FilesyncSharingSetup(get(), get(), filesync(), get()) }
    single { FilesyncMemberWrites(get<FilesyncSharing>(), get(), get()) }
    // Member writes go over peer on this app's token, as a mini app can't yet: their status is asked on it too.
    single { FilesyncPeerSends(get(), get<FilesyncSharing>(), get()) }
    single { FilesyncUploadQueue(get(), get(), get(), get(), get<FilesyncSharing>()::inherit, get(), get()) }
    single { filesync().let { FilesyncEditor(get(), it.uploads, it.fileHttp, get()) } }
    single { WebDropService(get(), get(), get(), get<AppClients>().of(WEBDROP_APP.slug).session) }
    single { WebDropShareFlowState(get()) }
    single { FilesyncShareFlowState(get()) }
    single { VaultShareFlowState(get()) }
    single { MomentShareFlowState(get()) }

    // Sticker library (saved "My Stickers" tray) — mirrors the Vault singles. The
    // Stickers drive is optional/on-demand (mounted lazily by StickerService), so it
    // is NOT in mandatorySyncDrives.
    single { StickerStream(get(), get(), get(), get(), get<OptionalDriveActivation>().firstSync(stickerLabeledDrive)) }
    singleOf(::StickerService)

    single<DefragSource> {
        // Probe for the Defragmenter's classifier: detects whether a
        // conversation file (fileType=8888) is salvageable via
        // ConversationMapper.mapToBasic. The mapper catches its own throws
        // and returns a degraded `ConversationState.Invalid` model in that
        // case, so we treat Invalid as the "unmappable" signal. An actual
        // exception escaping the call (rare) is also treated as unmappable.
        // ConversationMapper is a thin class with credentialsManager + dbm
        // deps; we construct one here rather than wiring it into DI.
        val mapper = ConversationMapper(
            credentialsManager = get(),
            dbm = get(),
        )
        val mapToBasicProbe: suspend (HomebaseFile) -> Throwable? = { file ->
            try {
                val ui = mapper.mapToBasic(file)
                if (ui.conversationState == ConversationState.Invalid) {
                    IllegalStateException("ConversationMapper returned Invalid state")
                } else {
                    null
                }
            } catch (t: Throwable) {
                t
            }
        }
        // Detects whether a chat-message file's appData.content can be decoded
        // as the runtime payload type ChatMessageStream.mapToMessageData would
        // pick. Returns null on success, the throwable on failure. Mirrors
        // ChatMessageStream.kt:454-496 so the Defragmenter agrees with what the
        // conversation list actually tries to render — three branches:
        //   1. Status messages → StatusMessageData
        //   2. Typed rich-content (Event=210, DiceRoll=212, future polls/etc.)
        //      → MessageContentParser.parse, which returns non-null for any
        //      known dataType. Even malformed typed content surfaces as
        //      MessageContent.X(null) so the bubble shows an unsupported-format
        //      chip rather than the message vanishing — that's still "decoded"
        //      from the Defragmenter's perspective. The unrecognized-dataType
        //      arm is the parser returning null itself.
        //   3. Everything else (plain text, media, link previews, Location's
        //      dataType 211 which has no typed-parser branch) → MessageAppData.
        val decodeMessageContentProbe: suspend (HomebaseFile) -> Throwable? = { file ->
            val appData = file.fileMetadata.appData
            val content = appData.content
            when {
                content.isNullOrEmpty() -> null
                appData.dataType == ChatProtocol.ChatStatusMessageDataType ->
                    runCatching {
                        OdinSystemSerializer.deserialize<StatusMessageData>(content)
                    }.exceptionOrNull()
                MessageContentParser.parse(appData.dataType, content) != null -> null
                else ->
                    runCatching {
                        OdinSystemSerializer.deserialize<MessageAppData>(content)
                    }.exceptionOrNull()
            }
        }
        LiveDefragSource(
            driveSyncManager = get(),
            credentialsManager = get(),
            databaseManager = get(),
            driveFileProvider = get<id.homebase.api.client.drives.files.DriveFileProvider>(),
            appDrives = get(),
            conversationService = get(),
            mapToBasicProbe = mapToBasicProbe,
            decodeMessageContentProbe = decodeMessageContentProbe,
        )
    }

    single {
        val prefs = get<UserPreferences>()
        // Hiding the developer menu hides the switch, so it turns the logging off too.
        val hitchLogging = combine(prefs.frameHitchLogging, prefs.preferenceState) { on, state -> on && state.showDeveloperMenu }
        ForegroundSession(heartbeat = getOrNull(), hitchLogging = hitchLogging)
    }
    viewModelOf(::AppViewModel)
    viewModelOf(::AppLoadingViewModel)
    single { CallDismissal() }
    viewModel { CallViewModel(get<CallService>(), dismissal = get()) }
    viewModel {
        val calls = get<CallService>()
        CallsViewModel(
            history = get<CallHistoryService>(),
            contacts = get<ContactService>().contacts,
            conversations = get(),
            session = calls,
            callsAvailable = calls.available,
            deleter = CallLogDeleter { id, forEveryone -> get<ChatMessageActionService>().deleteMessage(id, forEveryone) },
        )
    }
    viewModelOf(::HomeViewModel)
    // Manual `viewModel { ... }` rather than viewModelOf because the constructor
    // exceeds Koin's reified-generic helper ceiling (22 params). Adding the 23rd
    // (PostCreateIntroductionPreflightBus) overflowed the helpers; spelling the
    // injections out works fine.
    viewModel {
        ConversationListViewModel(
            reportingUrlProvider = get(),
            conversationStream = get(),
            chatMessageStream = get(),
            chatMessageSenderService = get(),
            chatMessageActionService = get(),
            viewOnceActions = get(),
            conversationService = get(),
            userPreferences = get(),
            fileOperationsProvider = get(),
            ownerSessionRepository = get(),
            credentialsManager = get(),
            ownerAvatarStatus = get(),
            audioRecorder = get(),
            audioWaveFormGenerator = get(),
            eventBus = get(),
            contactService = get(),
            connectionService = get(),
            connectionRequestService = get(),
            driveFileProvider = get<id.homebase.api.client.drives.files.DriveFileProvider>(),
            payloadReader = get(),
            shareContentProcessor = get(),
            vCardDescriptorFactory = get(),
            localVideoContextStore = get(),
            pendingNotificationTap = get(),
            cropResultBus = get(),
            drawResultBus = get(),
            postCreateIntroductionPreflightBus = get(),
            stickerStream = get(),
            stickerService = get(),
            stickerPermissionViewModel = get(StickerPermissionQualifier),
            liveLocationShareService = get(),
            liveLocationReceiveStore = get(),
            liveShareReadiness = get(),
            locationService = get(),
            driveSyncManager = get(),
            optionalDriveActivation = get(),
            albumSaver = get(),
            vaultFileSaver = get(),
            momentStream = get(),
        )
    }
    viewModelOf(::ArchivedConversationsViewModel)
    viewModelOf(::CreateConversationViewModel)
    viewModelOf(::CreateConversationGroupViewModel)
    viewModelOf(::SelectMembersViewModel)
    viewModelOf(::MessageInfoViewModel)
    viewModelOf(::ConversationSettingsViewModel)
    viewModelOf(::ConversationMediaViewModel)
    viewModelOf(::GroupSettingsViewModel)
    viewModelOf(::AddGroupMembersViewModel)
    viewModelOf(::EditConversationGroupViewModel)
    viewModel { ExtendPermissionViewModel(get(), get(), get(), getPermissionExtensionConfig()) }
    // Stickers permission VM — autoCheck=false so the missing-permissions dialog only
    // surfaces once the user actively enters the sticker feature (opens the tray or
    // saves/imports a sticker), mirroring Vault's lazy extend-permissions gate rather
    // than eagerly prompting on app launch.
    viewModel(StickerPermissionQualifier) {
        ExtendPermissionViewModel(
            get(),
            get(),
            get(),
            getStickerPermissionExtensionConfig(),
            autoCheck = false,
        )
    }
    viewModelOf(::FeedSettingsViewModel)
    viewModelOf(::ChatSettingsViewModel)
    viewModelOf(::FilesyncSettingsViewModel)
    viewModel {
        LocationViewModel(
            locationPreferences = get(),
            optionalDriveActivation = get(),
            trackingCoordinator = get(),
            pointStore = get(),
            uploaderService = get(),
            deviceDirectory = get(),
            contactRepository = get(),
            connectionService = get(),
            contactService = get(),
            emergencyContacts = get(),
            credentialsManager = get(),
            tracker = get(),
            receiveStore = get(),
            liveShareService = get(),
            conversationService = get(),
            emergencyLocateService = get(),
            authConnectionCoordinator = get(),
            privateDriveOptIn = get(),
            appPermissions = get(),
            emergencyShares = get(),
            setUp = get(LocationAppQualifier),
            gate = get(LocationAppQualifier),
        )
    }
    viewModelOf(::EmergencyContactPickerViewModel)
    // Manual block: the optional peerDomain (emergency-locate peer mode) arrives as a Koin
    // runtime parameter from the LocationPeerHistory route; the own-history call site passes none.
    viewModel { params ->
        LocationHistoryViewModel(
            deviceDirectory = get(),
            locationPreferences = get(),
            emergencyLocateStore = get(),
            driveActivation = get(),
            peerDomain = params.getOrNull(),
        )
    }
    // Manual block (not viewModelOf): the constructor has a `nowMs: () -> Long` param with a default;
    // viewModelOf would try to autowire that Function0 from Koin and fail at creation time.
    viewModel {
        LiveLocationViewModel(
            receiveStore = get(),
            contactService = get(),
            locationPreferences = get(),
            pointStore = get(),
            credentialsManager = get(),
            locationService = get(),
            deviceDirectory = get(),
            shareService = get(),
            driveActivation = get(),
        )
    }
    viewModel { params ->
        ShareLocationViewModel(
            conversationId = params.get(),
            previewProvider = get(),
            locationService = get(),
            locationPreferences = get(),
            liveShareReadiness = get(),
            liveLocationShareService = get(),
            chatMessageSenderService = get(),
            conversationStream = get(),
            fileOperationsProvider = get(),
        )
    }
    viewModel {
        ContactBookViewModel(
            repo = get(),
            contactInfo = get(),
            conversationService = get(),
            connectionService = get(),
            connectionRequestService = get(),
            userCircles = get(),
            overrideStore = get(),
            ownerSessionRepository = get(),
            authConnectionCoordinator = get(),
            eventBus = get(),
            setUp = get(ContactsAppQualifier),
            gate = get(ContactsAppQualifier),
        )
    }
    // Manual block: circleId/circleName arrive as Koin runtime parameters from the
    // CircleMemberAdd route — viewModelOf would try to autowire them from the DI graph.
    viewModel { params ->
        CircleMemberPickerViewModel(
            circleId = params.get(),
            circleName = params.get(),
            repo = get(),
            connectionService = get(),
        )
    }
    // Manual block: conversationId arrives as a Koin runtime parameter from the ShareContact route.
    viewModel { params ->
        ShareContactPickerViewModel(
            conversationId = params.get(),
            repo = get(),
            overrideStore = get(),
            chatMessageSenderService = get(),
            fileOperationsProvider = get(),
        )
    }
    viewModel {
        ContactDetailViewModel(
            savedStateHandle = get(),
            contactRepository = get(),
            contactInfo = get(),
            conversationService = get(),
            conversationStream = get(),
            chatMessageStream = get(),
            connectionService = get(),
            connectionRequestService = get(),
            connectionNetworkProvider = get(ContactsCredentials),
            ownerSessionRepository = get(),
            credentialsManager = get(),
            emergencyContacts = get(),
            overrideStore = get(),
            publicIdentityRepository = get(),
            followProvider = get(),
            followGraph = get(),
        )
    }
    viewModelOf(::AddContactViewModel)
    viewModelOf(::ContactBookSettingsViewModel)
    singleOf(::LocationDeviceDirectory)
    viewModel { params ->
        FindDeviceViewModel(
            deviceIdArg = params.getOrNull(),
            deviceDirectory = get(),
            locationPreferences = get(),
            driveActivation = get(),
        )
    }
    viewModel { params ->
        ChatMomentsViewModel(
            conversationId = params.get(),
            momentStream = get(),
            actions = get(),
            sender = get(),
            credentialsManager = get(),
            conversationStream = get(),
            contactService = get(),
            ownerSessionRepository = get(),
            conversationService = get(),
        )
    }
    viewModel { params ->
        MomentsFeedViewModel(
            momentsSource = params.getOrNull<MomentsSource>() ?: get<MomentsDriveSource>(),
            ownerSessionRepository = get(),
            authConnectionCoordinator = get(),
            eventBus = get(),
            momentsPreferences = get(),
        )
    }

    viewModelOf(::PostComposeViewModel)
    // Explicit (not viewModelOf) for Feed's own grant check and session.
    viewModel {
        FeedTimelineViewModel(
            timelineService = get(),
            reactionService = get(),
            channelService = get(),
            contactService = get(),
            credentialsManager = get(),
            ownerSession = get(),
            senderService = get(),
            reportingUrlProvider = get(),
            setUp = get(FeedAppQualifier),
            gate = get(FeedAppQualifier),
        )
    }
    viewModel {
        FollowingViewModel(get(), get(), get(), get(), setUp = get(FeedAppQualifier))
    }
    viewModel { ArticleWebViewModel(feed().session, get()) }
    viewModel { params ->
        PostDetailViewModel(
            postId = params.get(),
            timelineService = get(),
            commentsService = get(),
            reactionService = get(),
            senderService = get(),
            credentialsManager = get(),
            contactService = get(),
            stickerStream = get(),
            ownerSession = get(),
            reportingUrlProvider = get(),
            permissionService = get(),
            driveSyncManager = get(),
            driveActivation = get(),
            channelPostQueryService = get(),
            setUp = get(FeedAppQualifier),
            origin = params.getOrNull(),
        )
    }
    viewModel { params ->
        MomentDetailViewModel(
            momentId = params.get(),
            initialPayloadKey = params.getOrNull(),
            momentsSource = params.get(),
            postSender = get(),
            credentialsManager = get(),
            userPreferences = get(),
            momentGroupService = get(),
            conversationStream = get(),
            contactService = get(),
            driveFileProvider = get(),
            payloadReader = get(),
            fileOperationsProvider = get(),
            recipientLookup = get(),
            payloadDownloadService = get(),
            albumSaver = get(),
        )
    }
    single(VaultAppQualifier) { AppSetUp(VAULT_MINI_APP, get<AppClients>().of(VAULT_APP.slug).session, get(), get<kotlinx.coroutines.CoroutineScope>()) }
    single(VaultAppQualifier) {
        MiniAppGate(
            grantOf(VAULT_APP, getVaultPermissionExtensionConfig()),
            get<AppSetUp>(VaultAppQualifier),
            get<kotlinx.coroutines.CoroutineScope>(),
            mounts = mountsOf(VAULT_APP, VaultInstall(get<OptionalDriveActivation>(), get(), get(), get(), get<CredentialsManager>(), get<AppClients>().of(VAULT_APP.slug).files)::invoke),
        )
    }
    single<UserCircleBackend> { DefaultUserCircleBackend(get(), get()) }
    single { UserCircleService(get()) }
    viewModel {
        CreateCircleViewModel(get(), ExtendPermissionCircleAccess(ownPermissionCheck(CONTACTS_APP, getContactsAppPermissionExtensionConfig(), recheckOnAuthorizationFailure = false)))
    }
    single(WebDropAppQualifier) { AppSetUp(WEBDROP_MINI_APP, get<AppClients>().of(WEBDROP_APP.slug).session, get(), get<kotlinx.coroutines.CoroutineScope>()) }
    single(WebDropAppQualifier) {
        MiniAppGate(
            grantOf(WEBDROP_APP, getWebDropPermissionExtensionConfig()),
            get<AppSetUp>(WebDropAppQualifier),
            get<kotlinx.coroutines.CoroutineScope>(),
            mounts = mountsOf(WEBDROP_APP),
        )
    }
    single(FeedAppQualifier) { AppSetUp(FEED_MINI_APP, feed().session, get(), get<kotlinx.coroutines.CoroutineScope>()) }
    single(FeedAppQualifier) {
        MiniAppGate(
            grantOf(FEED_APP, getFeedAppPermissionExtensionConfig()),
            get<AppSetUp>(FeedAppQualifier),
            get<kotlinx.coroutines.CoroutineScope>(),
            mounts = mountsOf(FEED_APP),
        )
    }
    single(ContactsAppQualifier) { AppSetUp(CONTACTS_MINI_APP, contacts().session, get(), get<kotlinx.coroutines.CoroutineScope>()) }
    // Chat's contacts drive is Contacts' too: nothing of its own to mount, and its data is on the device.
    single(ContactsAppQualifier) {
        MiniAppGate(
            grantOf(CONTACTS_APP, getContactsAppPermissionExtensionConfig()),
            get<AppSetUp>(ContactsAppQualifier),
            get<kotlinx.coroutines.CoroutineScope>(),
            onDevice = onDevice(SystemDriveConstants.contactDrive),
        )
    }
    single(LocationAppQualifier) { AppSetUp(LOCATION_MINI_APP, get<AppClients>().of(LOCATION_APP.slug).session, get(), get<kotlinx.coroutines.CoroutineScope>()) }
    single(LocationAppQualifier) {
        MiniAppGate(
            grantOf(LOCATION_APP, getLocationPermissionExtensionConfig()),
            get<AppSetUp>(LocationAppQualifier),
            get<kotlinx.coroutines.CoroutineScope>(),
            mounts = mountsOf(LOCATION_APP),
        )
    }
    single(PhotosAppQualifier) { AppSetUp(PHOTOS_MINI_APP, photos().session, get(), get<kotlinx.coroutines.CoroutineScope>()) }
    // Checked once Photos is signed in, not on open: an uninstall tells the phone nothing, but its sign-in fails then.
    single(PhotosAppQualifier) {
        MiniAppGate(
            grantOf(PhotobaseProtocol.App, getPhotobasePermissionExtensionConfig()),
            get<AppSetUp>(PhotosAppQualifier),
            get<kotlinx.coroutines.CoroutineScope>(),
            mounts = mountsOf(PhotobaseProtocol.App),
            onNotInstalled = get<PhotobaseUninstallCleanup>()::onNotInstalled,
        )
    }
    viewModel { PhotosSetUpViewModel(photos(), get(PhotosAppQualifier)) }
    single {
        val drives = get<DriveQueryProvider>()
        PhotobaseUninstallCleanup(
            isInstalled = { drives.isAppRegistered(PhotobaseProtocol.App.slug) },
            forget = {
                // Locally first: the shared registry is a network write, and its failing mustn't stop the wipe.
                if (photosMounted()) get<AuthConnectionCoordinator>().unmountDrive(PhotobaseProtocol.DriveAlias, persist = false)
                // A 403 took it out already: forget that too, or a grant check would mount it again.
                else get<DriveSyncManager>().unmountDrive(PhotobaseProtocol.DriveAlias)
                get<PhotoGalleryStore>().forget()
                get<PhotoGalleries>().forget()
                get<PhotoAlbumSource>().forget()
                get<PhotoAlbumList>(PhoneFoldersQualifier).forget()
                get<PhotoAlbums>(MomentAlbumsQualifier).forget()
                get<PhotoBackupEntry>().forgetDrive()
                // The next install asks for the qualities again, and turns backup on with them.
                get<PhotoBackupController>().takeIf { it.isSupported && !it.settings.value.qualityUnconfirmed }
                    ?.update { it.copy(qualityUnconfirmed = true) }
                // Also when a 403 took the drive out of this session, or it would stay in the list every device mounts from.
                val registry = get<DriveRegistry>()
                if (registry.loadDrives().any { it.drive.alias == PhotobaseProtocol.DriveAlias }) {
                    try {
                        registry.removeDrive(PhotobaseProtocol.DriveAlias)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w(tag = "Photobase", throwable = e) { "couldn't take Photos out of the drive registry" }
                    }
                }
            },
            scope = get<kotlinx.coroutines.CoroutineScope>(),
        )
    }
    viewModel { PhotobaseSetupViewModel(get(PhotosAppQualifier), backup = get<PhotoBackupController>().takeIf { it.isSupported }) }
    viewModel { BackupSettingsViewModel(get()) }
    viewModel { PhotobaseSettingsViewModel(get()) }
    single<PhotoMoveServer> { photos().let { HttpPhotoMoveServer(it.fileHttp, it.files) } }
    single {
        val store = get<PhotoGalleryStore>()
        PhotoMover(
            server = get(),
            filesOf = store::filesOf,
            binned = { store.filesOn(PhotoShelf.Bin) },
            sync = { syncPhotos() },
        )
    }
    single {
        val photos = photos()
        PhotobaseRecord(
            getFileHeaderByUid = { driveId, uniqueId -> photos.files.getFileHeaderByUid(driveId, uniqueId) },
            uploadFile = { request -> photos.uploads.uploadFile(request) },
            updateFileByUniqueId = { request -> photos.uploads.updateFileByUniqueId(request) },
            softDelete = { fileId, versionTag ->
                val answer = photos.fileHttp.softDeleteFiles(PhotobaseProtocol.DriveAlias, listOf(FileVersionTag(fileId, versionTag))).results.firstOrNull { it.fileId == fileId }
                answer?.errorCode ?: if (answer == null) throw IllegalStateException("no answer for $fileId") else null
            },
        )
    }
    single<PhotoAlbumSource> { photoAlbums(AlbumKind.Album) }
    single<PhotoAlbumList>(PhoneFoldersQualifier) { photoAlbums(AlbumKind.PhoneFolder) }
    single(MomentAlbumsQualifier) { photoAlbums(AlbumKind.Moments) }
    single {
        val photos = photos()
        val chat = get<CredentialsManager>()
        MomentCopies(
            fileOps = get(),
            ready = combine(get<OptionalDriveActivation>().isActivatedFlow(photosLabeledDrive), photos.driveKeys.lockedDrives) { mounted, locked ->
                mounted && PhotobaseProtocol.DriveAlias !in locked
            }.distinctUntilChanged(),
            readyNow = { photosMounted() && PhotosDrive(photos).notReadyNow() == null },
            dedupe = ServerBackupDedupe(photos.query),
            albums = get(MomentAlbumsQualifier),
            outboxSync = get(),
            uploadService = get(),
            scope = supervisedScope("moment-copies", ioDispatcher),
            copyFile = photos.uploads::copyFile,
            // The Chat app holds the Moments drive; Photos doesn't.
            sourceToken = { chat.getActiveCredentials()?.clientAccessToken },
        )
    } bind MomentPhotoLibrary::class
    single {
        val copies = get<MomentCopies>()
        OldMomentsToPhotos(
            get(), get(), get(), get<OptionalDriveActivation>().isActivatedFlow(momentsLabeledDrive), get(), copies.ready, copies::isReady, copies::copyOldMoment, copies::send,
            supervisedScope("old-moments", ioDispatcher),
        )
    }
    single { PhotoCommentsService(get(), get(), get(), get(), get(), get(), photos().query, get()) }
    single { PhotoActionService(get(), get(), get(), get(), photos().reactions) }
    factory<PhotoInfoSource> {
        val photos = photos()
        val editor = PhotoHeaderEditor(
            header = { driveId, fileId -> photos.files.getFileHeader(driveId, fileId) },
            update = { request -> photos.uploads.updateFileByFileId(request) },
            sync = { syncPhotos() },
        )
        DrivePhotoInfoSource(get(), get(), get(), editor)
    }
    // The tab's own gallery has no parameter.
    viewModel { params -> photoGalleryViewModel(params.getOrNull<PhotoGallery>() ?: PhotoGallery.Library) }
    viewModel {
        val galleries = get<PhotoGalleries>()
        PhotoLibraryViewModel(PhotoGallery.away.map { it to galleries.of(it).days.days }, get(), get(PhoneFoldersQualifier), get<PhotoAlbums>(MomentAlbumsQualifier), writeScope = get(),
            firstSync = photosFirstSync(), recount = { PhotoGallery.away.forEach { galleries.of(it).days.recount() } }, syncAgain = get<MiniAppGate>(PhotosAppQualifier)::syncAgain)
    }
    single(FilesyncAppQualifier) { AppSetUp(FILESYNC_MINI_APP, filesync().session, get(), get<kotlinx.coroutines.CoroutineScope>()) }
    single(FilesyncAppQualifier) {
        MiniAppGate(
            grantOf(FilesyncProtocol.App, getFilesyncPermissionExtensionConfig()),
            get<AppSetUp>(FilesyncAppQualifier),
            get<kotlinx.coroutines.CoroutineScope>(),
            // Mounts nothing, so nothing of it is on this device: Drive's own part waits on it until the grant reads Drive's drive.
            ownDrive = FilesyncProtocol.App.drives.single(),
        )
    }
    single(EmailAppQualifier) { AppSetUp(EMAIL_MINI_APP, get<AppClients>().of(EMAIL_APP.slug).session, get(), get<kotlinx.coroutines.CoroutineScope>()) }
    // Email's own grant means its drive exists: the server makes it with the grant.
    single(EmailAppQualifier) {
        MiniAppGate(
            grantOf(EMAIL_APP, getEmailPermissionExtensionConfig()),
            get<AppSetUp>(EmailAppQualifier),
            get<kotlinx.coroutines.CoroutineScope>(),
            mounts = mountsOf(EMAIL_APP),
        )
    }
    viewModelOf(::SettingsViewModel)
    viewModel {
        val cards = get<ProfileCardSource>()
        ProfileAvatarEditViewModel(OwnerSessionAvatar(get()), get(), get(), get(), storageQuota = get()) { cards.circles() }
    }
    factoryOf(::PeerCardLoader)
    viewModel { params -> CardViewerViewModel(OdinId(params.get<String>()), get<PeerCardLoader>()::payload, ::createCardHost) }
    viewModel { ProfileCardViewModel(get(), get(), get(), ownPermissionCheck(CONTACTS_APP, getProfileWritePermissionExtensionConfig(), recheckOnAuthorizationFailure = false), get<ProfileCardSender>(), ::createCardHost) }
    viewModelOf(::NotificationSettingsViewModel)
    viewModelOf(::DeveloperMenuViewModel)
    viewModelOf(::EnrollmentCandidatesViewModel)
    viewModelOf(::DeveloperScheduledPushTestViewModel)
    viewModelOf(::AppearanceSettingsViewModel)
    viewModelOf(::MediaSettingsViewModel)
    viewModelOf(::KeyboardSettingsViewModel)
    viewModelOf(::StorageSettingsViewModel)
    viewModelOf(::AccountSettingsViewModel)
    viewModelOf(::DefragmenterViewModel)
    viewModelOf(::HelpViewModel)
    viewModelOf(::ConnectRequestViewModel)
    viewModelOf(::LoginViewModel)
    singleOf(::DesktopViewModel)
    factoryOf(::PrivateDriveOptIn)
    viewModel {
        FilesyncViewModel(
            repository = get(),
            uploadQueue = get(),
            editor = get(),
            setUp = get(FilesyncAppQualifier),
            gate = get(FilesyncAppQualifier),
            eventBus = get(),
            webDropShareFlowState = get(),
            filesyncShareFlowState = get(),
            shareContentProcessor = get(),
            privateDriveOptIn = get(),
            discussions = get(),
            filesyncSharing = get(),
            sharingSetup = get(),
            shareMessages = get(),
            peerSends = get(),
            writeScope = get(),
        )
    }
    single<OpenedFileGateway> { DefaultOpenedFileGateway(get(), get(), get(), get(), filesync()) }
    viewModel { params -> OpenedFileViewModel(params.get(), get()) }
    viewModel { FilesyncTrashViewModel(get(), get()) }
    viewModel { FilesyncRecentViewModel(get(), get(), get()) }
    viewModel {
        WebDropViewModel(
            webDropService = get(),
            webDropStream = get(),
            webDropShareFlowState = get(),
            shareContentProcessor = get(),
            setUp = get(WebDropAppQualifier),
            gate = get(WebDropAppQualifier),
        )
    }
    viewModel {
        VaultViewModel(
            vaultPreferences = get(),
            vaultStream = get(),
            vaultService = get(),
            vaultUploaderService = get(),
            eventBus = get(),
            optionalDriveActivation = get(),
            driveRegistry = get(),
            localAttachmentStore = get(),
            fileOperationsProvider = get(),
            driveSyncManager = get(),
            cropResultBus = get(),
            drawResultBus = get(),
            webDropShareFlowState = get(),
            vaultShareFlowState = get(),
            shareContentProcessor = get(),
            privateDriveOptIn = get(),
            setUp = get(VaultAppQualifier),
            gate = get(VaultAppQualifier),
        )
    }
    viewModel { VaultSettingsViewModel(vaultPreferences = get()) }

    viewModel {
        EmailViewModel(
            emailPreferences = get(),
            optionalDriveActivation = get(),
            mailProvider = get(),
            emailStream = get(),
            credentialsManager = get(),
            privateDriveOptIn = get(),
            emailSession = get<AppClients>().of(EMAIL_APP.slug).session,
            setUp = get(EmailAppQualifier),
            gate = get(EmailAppQualifier),
        )
    }
    // On Email's own sign-in, as a drive Email made grants Chat nothing; its status on this app's, as it answers before Email has one.
    factory {
        val email = get<AppClients>().of(EMAIL_APP.slug)
        MailProvider(get(), email.session.credentials, statusCredentials = get(), onRefused = { email.signOutIfRefused() })
    }
    single { EmailStream(get(), get(), get(), get(), get<OptionalDriveActivation>().firstSync(EMAIL_APP)) }
    singleOf(::EmailService)
    viewModelOf(::EmailSetupViewModel)
    viewModelOf(::EmailSecretsViewModel)
    viewModelOf(::EmailSettingsViewModel)
    viewModelOf(::EmailModeSwitchViewModel)
    viewModel { params ->
        VaultNoteEditorViewModel(
            sectionId = params.values[0] as? Uuid,
            editEntryId = params.values.getOrNull(1) as? Uuid,
            vaultStream = get(),
            vaultService = get(),
            vaultUploaderService = get(),
            fileOperationsProvider = get(),
        )
    }
}

/**
 * The Koin module with the bindings only this platform can provide (file operations, call and share
 * plumbing). Calling it only builds the module; nothing is instantiated until Koin resolves a binding.
 * Safe to call more than once; each call returns a new module.
 */
expect fun platformModule(): Module

/** All Koin modules for the application. */
val allModules = listOf(
    platformModule(),
    apiModule,
    appModule,
    id.homebase.imageeditor.ui.di.imageEditorModule,
)

private suspend fun recordCallEvent(
    credentials: CredentialsManager,
    sender: ChatMessageSenderService,
    peer: String,
    event: CallEventDescriptor,
) {
    val self = credentials.getActiveDomain()?.domainName ?: return
    sender.sendNewTypedMessage(
        messageUniqueId = Uuid.random(),
        conversationId = XorIdUtil.getNewXorId(self, peer),
        content = MessageContent.CallEvent(event),
        previousMessageUniqueId = null,
    )
}

private fun Scope.photoBackupController(): PhotoBackupController {
    val now = { UnixTimeUtc.now().milliseconds }
    val scope = supervisedScope("photo-backup", ioDispatcher)
    val photos = photos()
    val ledger = BackupLedger(get<DatabaseManager>().deviceBackup, now)
    val settings = BackupSettingsStore(get())
    val results = BackupOutboxResults(ledger, get(), PhotobaseProtocol.DriveAlias, scope)
    val platform = createPhotoBackupPlatform(get())
    val run = platform?.let { backup ->
        backup.listenForUploadResults?.invoke(ledger, get(), scope)
        get<OutboxSync>().holdBulkSends = {
            // Runs inside chat's send loop, which a backup problem must not take down.
            try {
                get<DatabaseManager>().outbox.existsBulkByDrive(PhotobaseProtocol.DriveAlias) &&
                    backup.probe.holdsBulkSends(settings.settings.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = "PhotoBackup", throwable = e) { "could not read the network for held sends" }
                false
            }
        }
        val exports = HashedExports(backup.source, get())
        val hasher = AssetHasher(exports, get())
        val folders = PhoneFolders(albums = { backup.source.albums() }, ensure = get<PhotobaseRecord>()::ensurePhoneFolder)
        val requests = BackupRequestBuilder(get(), hasher, settings = { settings.settings.value }, phoneFolders = folders)
        val outbox = OutboxBackupUploader(get(), exports, hasher, requests, get(), get(), scope)
        val uploader = backup.uploader?.invoke(BackgroundUploaderContext(outbox, requests, exports, photos.uploads, get()) { settings.settings.value.wifiOnly }) ?: outbox
        val storageQuota = get<StorageQuota>()
        PhotoBackupRun(
            settings = { settings.settings.value },
            ledger = ledger,
            source = backup.source,
            hasher = hasher,
            dedupe = ServerBackupDedupe(photos.query),
            uploader = uploader,
            results = results,
            probe = backup.probe,
            auth = {
                withTimeoutOrNull(BACKUP_AUTH_RESTORE_TIMEOUT) {
                    get<YouAuthFlowManager>().authState.first { state -> state !is YouAuthState.Initializing }
                }
                get<CredentialsManager>().hasActiveCredentials()
            },
            scheduler = backup.triggers,
            isStorageFull = { refresh ->
                if (refresh) storageQuota.refresh()
                storageQuota.state.value.isFull
            },
            drive = PhotosDrive(photos),
            workDispatcher = backgroundCpuDispatcher,
            onReset = folders::forget,
        )
    }
    val configFile = PhotobaseConfigFile(get())
    val controller = PhotoBackupController(run, settings, BackupPushSchedule(get(), get(), now), configFile, results, platform?.triggers, scope)
    // Any new sign-in brings the key: a Set up's, a sign-in again's, or one a locked keychain held back.
    controller.status?.let { status ->
        // Read before the launch, so a sign-in landing before the collector starts still counts.
        val resume = SignInResume(photos.session.signIn.value)
        scope.launch {
            combine(photos.session.signIn, status) { token, now -> resume.resumes(token, now.pauseReason) }.collect { resumes ->
                if (!resumes) return@collect
                try {
                    withContext(Dispatchers.Main) { controller.onDriveKeyArrived() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One failure mustn't end the wake-ups for the rest of the process.
                    Logger.e(e, "PhotoBackup") { "couldn't resume backup after the drive key arrived" }
                }
            }
        }
    }
    return controller
}

private fun Scope.folderImport(): FolderImport {
    val storageQuota = get<StorageQuota>()
    val photos = photos()
    return FolderImport(
        folders = importFolders(),
        store = KeyValueFolderImportStore(get()),
        fileOps = get(),
        settings = { get<PhotoBackupController>().settings.value },
        dedupe = ServerBackupDedupe(photos.query),
        drive = PhotosDrive(photos),
        isStorageFull = { storageQuota.refresh(); storageQuota.state.value.isFull },
        outboxSync = get(),
        uploadService = get(),
        eventBus = get(),
        scope = supervisedScope("folder-import", ioDispatcher),
    )
}

private fun Scope.photoDrops(): PhotoDrops {
    val storageQuota = get<StorageQuota>()
    val photos = photos()
    return PhotoDrops(
        reader = droppedFileReader(),
        fileOps = get(),
        settings = { get<PhotoBackupController>().settings.value },
        dedupe = ServerBackupDedupe(photos.query),
        drive = PhotosDrive(photos),
        isStorageFull = { storageQuota.refresh(); storageQuota.state.value.isFull },
        outboxSync = get(),
        uploadService = get(),
        eventBus = get(),
        scope = supervisedScope("photo-drops", ioDispatcher),
    )
}

// A background start hasn't read the stored sign-in yet: only one found missing pauses before the hand-off asks.
private class PhotosDrive(private val photos: AppClient) : BackupDrive {
    override val notReady get() = BackupPauseReason.NeedsSignIn.takeIf { photos.session.needsSetUp.value }

    override val signedIn get() = photos.session.signedIn

    override suspend fun signOutIfRefused() = photos.signOutIfRefused()

    override suspend fun notReadyNow(): BackupPauseReason? {
        if (!photos.session.ready()) return BackupPauseReason.NeedsSignIn
        return try {
            photos.driveKeys.lockingKey(PhotobaseProtocol.DriveAlias)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Otherwise the server couldn't say: the hand-off waits for it.
            BackupPauseReason.NeedsSignIn.takeIf { e.isMissingDriveKey() }
        }
    }
}

private val BACKUP_AUTH_RESTORE_TIMEOUT = 20.seconds
private const val CALL_WS_HOLD = "call"

private fun org.koin.core.scope.Scope.photosMounted(): Boolean = get<OptionalDriveActivation>().isActivated(photosLabeledDrive)

// syncDrive throws on a drive that isn't mounted, which it may stop being between the check and the call.
private fun Scope.syncPhotos() {
    if (photosMounted()) runCatching { get<DriveSyncManager>().syncDrive(PhotobaseProtocol.DriveAlias) }
}

private fun Scope.photoAlbums(kind: AlbumKind): PhotoAlbums {
    val query = photos().query
    return PhotoAlbums(
        store = get(),
        record = get(),
        mover = get(),
        taggedOnServer = { query.photosTagged(it) },
        changes = get<EventBus>().events.newPhotoRecords(),
        scope = get(),
        sync = { syncPhotos() },
        kind = kind,
    )
}

/** Each gallery has its own store and day index. */
private fun Scope.photoGalleryViewModel(gallery: PhotoGallery): PhotoGalleryViewModel {
    val drives = get<DriveSyncManager>()
    val downloads = get<PayloadDownloadService>()
    val opened = get<PhotoGalleries>().of(gallery)
    val deviceSave = PhotoDeviceSave(get(), get(), get())
    val fileOps = get<FileOperationsProvider>()
    val index = opened.days
    return PhotoGalleryViewModel(
        source = opened.store,
        gallery = gallery,
        mover = get(),
        refresh = { syncPhotos() },
        driveState = drives.driveStatuses.map { it[PhotobaseProtocol.DriveAlias]?.state },
        firstSync = photosFirstSync(),
        syncAgain = get<MiniAppGate>(PhotosAppQualifier)::syncAgain,
        libraryDays = index.days,
        touchedDays = index.touched,
        countFailed = index.failed,
        recount = index::recount,
        moveScope = get(),
        albumSource = get(),
        phoneFolders = get(PhoneFoldersQualifier),
        momentAlbums = get<PhotoAlbums>(MomentAlbumsQualifier),
        comments = get(),
        actions = get(),
        photoInfo = get(),
        exportForShare = PhotoShareExport(downloads, get())::export,
        saveToDevice = deviceSave::save,
        discardRefused = deviceSave::discard,
        momentPicks = PhotoMomentFiles(download = { downloads.exportOriginal(it, "moment_src_") }, deleteFile = { fileOps.deleteTempFile(it) })::picks,
    )
}

private fun Scope.photosFirstSync() = get<MiniAppGate>(PhotosAppQualifier).firstSync(get<OptionalDriveActivation>().firstSync(PhotobaseProtocol.App))

private fun Scope.photos() = get<AppClients>().of(PhotobaseProtocol.App.slug)

private fun Scope.filesync() = get<AppClients>().of(FilesyncProtocol.App.slug)

private fun Scope.feed() = get<AppClients>().of(FEED_APP.slug)

private fun Scope.contacts() = get<AppClients>().of(CONTACTS_APP.slug)

/** A mini-app's own permission check, run when asked: on its own sign-in, against [config], its own registration. */
private fun Scope.ownPermissionCheck(app: HomebaseApp, config: PermissionExtensionConfig, recheckOnAuthorizationFailure: Boolean = true) =
    get<AppClients>().of(app.slug).let { ExtendPermissionViewModel(it.grant, it.session.credentials, get(), config, autoCheck = false, recheckOnAuthorizationFailure) }

private fun Scope.mountsOf(app: HomebaseApp, mount: (suspend () -> Unit)? = null): List<MiniAppDrive> {
    val activation = get<OptionalDriveActivation>()
    val denied = get<DriveSyncManager>().deniedDrives
    return app.labeledDrives.map { drive ->
        MiniAppDrive(
            drive.drive, { activation.isActivated(drive) }, denied.map { drive.drive.alias in it }, onDevice(drive.drive),
            open = { activation.open(app) }, syncAgain = { activation.syncAgain(drive) }, mount = mount ?: { activation.mountOnInstall(drive) },
        )
    }
}

// Synced here, or in this device's copy of the registry: what an app opens on offline.
private fun Scope.onDevice(drive: TargetDrive): suspend () -> Boolean {
    val statuses = get<DriveSyncManager>().driveStatuses
    val registry = get<DriveRegistry>()
    return { drive.alias in statuses.value || registry.hasDrive(drive.alias) }
}

private fun Scope.grantOf(app: HomebaseApp, config: PermissionExtensionConfig) =
    get<AppClients>().of(app.slug).let { MiniAppGrant(it.grant, it.session.credentials, get(), config, get<AuthConnectionCoordinator>().isOnline) }
