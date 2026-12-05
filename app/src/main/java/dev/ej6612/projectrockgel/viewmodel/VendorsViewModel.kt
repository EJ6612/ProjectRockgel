package dev.ej6612.projectrockgel.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ViewModelProvider
import dev.ej6612.projectrockgel.data.local.dao.*
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.relation.VendorWithChecklists
import dev.ej6612.projectrockgel.model.Vendor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What the vendor detail page should show.
 *
 * Kept separate from a plain nullable value so the screen can tell
 * "still loading" apart from "this vendor no longer exists".
 */
sealed interface VendorDetailState {
    data object Loading : VendorDetailState
    data object NotFound : VendorDetailState
    data class Loaded(val details: VendorWithChecklists) : VendorDetailState
}

/**
 * Shared ViewModel for the vendor list and vendor detail page.
 * Adding and editing vendors is handled by [VendorEditorViewModel].
 */
class VendorsViewModel(
    private val vendorDao: VendorDao
) : ViewModel() {

    // Basic vendor list for a vendor-list screen.
    val vendors: StateFlow<List<Vendor>> =
        vendorDao.observeVendors()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = emptyList()
            )

    // Live data for one vendor's full page, including linked checklists.
    // The screen collects this with an initial value of VendorDetailState.Loading.
    fun observeVendorDetail(vendorId: String): Flow<VendorDetailState> =
        vendorDao.observeVendorWithChecklists(vendorId).map { details ->
            if (details == null) {
                VendorDetailState.NotFound
            } else {
                VendorDetailState.Loaded(details)
            }
        }

    fun saveVendor(vendor: Vendor) {
        viewModelScope.launch {
            vendorDao.save(vendor)
        }
    }

    fun deleteVendor(vendor: Vendor) {
        viewModelScope.launch {
            vendorDao.delete(vendor)
        }
    }

    fun linkVendorToChecklist(
        vendorId: String,
        checklistId: String
    ) {
        viewModelScope.launch {
            vendorDao.linkVendorToChecklist(
                VendorChecklistCrossRef(
                    vendor_id = vendorId,
                    checklist_id = checklistId
                )
            )
        }
    }

    fun unlinkVendorFromChecklist(
        vendorId: String,
        checklistId: String
    ) {
        viewModelScope.launch {
            vendorDao.unlinkVendorFromChecklist(
                vendorId = vendorId,
                checklistId = checklistId
            )
        }
    }
}


class VendorsViewModelFactory(
    private val vendorDao: VendorDao
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(VendorsViewModel::class.java)) {
            return VendorsViewModel(vendorDao) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}


