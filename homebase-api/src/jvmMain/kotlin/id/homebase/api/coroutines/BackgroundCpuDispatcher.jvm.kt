package id.homebase.api.coroutines

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

actual val backgroundCpuDispatcher: CoroutineDispatcher = Dispatchers.Default
