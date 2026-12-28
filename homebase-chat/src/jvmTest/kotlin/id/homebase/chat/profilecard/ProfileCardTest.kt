package id.homebase.chat.profilecard

import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.conversationlist.RecipientType
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.chat.services.testConversation
import id.homebase.core.contacts.ContactUiModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class ProfileCardTest {

    @Test
    fun aCardRoundTripsUnderItsOwnDataType() {
        val content = MessageContent.ProfileCard(ProfileCardDescriptor())
        assertEquals(222, MessageContentParser.dataTypeFor(content))
        val parsed = MessageContentParser.parse(ChatProtocol.ChatProfileCardMessageDataType, MessageContentParser.serialize(content))
        assertEquals(content, parsed)
    }

    @Test
    fun aCircleCardNamesItsCircleAndACardSentBeforeThatIsThePublicCard() {
        val circle = MessageContent.ProfileCard(ProfileCardDescriptor(circleId = "bb2683fa402aff866e771a6495765a15", cardId = "0d6f3c1e-6f0b-4c5b-9d7a-2f1f6f0a9b11"))
        assertEquals(circle, MessageContentParser.parse(ChatProtocol.ChatProfileCardMessageDataType, MessageContentParser.serialize(circle)))

        val older = assertIs<MessageContent.ProfileCard>(MessageContentParser.parse(ChatProtocol.ChatProfileCardMessageDataType, """{"schemaVersion":1}"""))
        assertNull(older.descriptor?.circleId)
        assertNull(older.descriptor?.cardId)
        assertEquals(1, older.descriptor?.schemaVersion)
    }

    @Test
    fun aCardItCannotReadStillRendersAsACardWithNoDescriptor() {
        for (json in listOf("""{"schemaVersion":0}""", "not json")) {
            val parsed = assertIs<MessageContent.ProfileCard>(MessageContentParser.parse(ChatProtocol.ChatProfileCardMessageDataType, json))
            assertNull(parsed.descriptor)
        }
    }

    @Test
    fun aNewerCardWithFieldsThisAppDoesNotKnowStillParses() {
        val parsed = assertIs<MessageContent.ProfileCard>(
            MessageContentParser.parse(ChatProtocol.ChatProfileCardMessageDataType, """{"schemaVersion":2,"extra":"x"}"""),
        )
        assertEquals(2, parsed.descriptor?.schemaVersion)
    }

    @Test
    fun aCardCannotBeForwardedOutOfTheAudienceItWasSentTo() {
        assertEquals(false, MessageContent.ProfileCard(ProfileCardDescriptor()).actions.allowForward)
    }

    @Test
    fun theOpenCardTargetIsTheSendersCardPage() {
        assertEquals("https://frodo.dotyou.cloud/card", profileCardUrl("frodo.dotyou.cloud"))
    }

    private fun contact(id: String) = RecipientModel.Contact(ContactUiModel(Uuid.random(), OdinId(id), id, "X"))
    private fun chat(vararg others: String) =
        RecipientModel.Conversation(EnrichedConversationUiModel(testConversation(Uuid.random(), "me.test", others.toList()), emptyList(), emptyList()))

    @Test
    fun aCircleCardGoesOnlyToItsMembersAndGroupsMadeOfThem() {
        val noteToSelf = RecipientModel.Conversation(
            EnrichedConversationUiModel(testConversation(ChatProtocol.ConversationWithYourselfId, "me.test", emptyList()), emptyList(), emptyList()),
        )
        val annaChat = chat("anna.test")
        val benChat = chat("ben.test")
        val circleGroup = chat("anna.test", "cleo.test")
        val mixedGroup = chat("anna.test", "ben.test")
        val groups = listOf(
            RecipientGroupModel(RecipientType.You, listOf(noteToSelf)),
            RecipientGroupModel(RecipientType.Recents, listOf(annaChat, benChat, circleGroup, mixedGroup)),
            RecipientGroupModel(RecipientType.Contacts, listOf(contact("anna.test"), contact("ben.test"))),
            RecipientGroupModel(RecipientType.Groups, listOf(mixedGroup)),
        )

        val kept = groups.withinCircle(members = setOf("anna.test", "cleo.test"), self = "me.test")

        assertEquals(
            listOf(
                RecipientGroupModel(RecipientType.You, listOf(noteToSelf)),
                RecipientGroupModel(RecipientType.Recents, listOf(annaChat, circleGroup)),
                RecipientGroupModel(RecipientType.Contacts, listOf(groups[2].recipients[0])),
            ),
            kept,
        )
    }

    @Test
    fun aChatWhoseMembersHaveNotLoadedIsNotOfferedForACircleCard() {
        val placeholder = RecipientModel.Conversation(
            EnrichedConversationUiModel(testConversation(Uuid.random(), "me.test", listOf("ben.test")).copy(participants = emptyList()), emptyList(), emptyList()),
        )
        val groups = listOf(RecipientGroupModel(RecipientType.Recents, listOf(placeholder)))

        assertEquals(emptyList(), groups.withinCircle(members = setOf("anna.test"), self = "me.test"))
    }

    @Test
    fun aChatWithOnlyYouInItIsNotOfferedForACircleCard() {
        val legacySelf = RecipientModel.Conversation(
            EnrichedConversationUiModel(testConversation(Uuid.random(), "me.test", emptyList()), emptyList(), emptyList()),
        )
        val groups = listOf(RecipientGroupModel(RecipientType.Recents, listOf(legacySelf)))

        assertEquals(emptyList(), groups.withinCircle(members = setOf("anna.test"), self = "me.test"))
    }
}
