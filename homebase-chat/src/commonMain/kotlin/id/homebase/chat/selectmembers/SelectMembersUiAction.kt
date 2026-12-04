package id.homebase.chat.selectmembers

import id.homebase.core.contacts.ContactUiModel

sealed interface SelectMembersUiAction {
    data object BackClicked : SelectMembersUiAction
    data object NextClicked : SelectMembersUiAction
    data object RefreshClicked : SelectMembersUiAction
    data class ContactClicked(val contact: ContactUiModel): SelectMembersUiAction
}