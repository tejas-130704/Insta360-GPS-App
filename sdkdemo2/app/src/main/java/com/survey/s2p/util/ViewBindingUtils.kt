package com.survey.s2p.util

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.ParameterizedType

object ViewBindingUtils {

    private val KNOWN_BINDINGS = mapOf(
        "SurveyListActivity" to "com.survey.s2p.databinding.ActivitySurveyListBinding",
        "SurveyDashboardActivity" to "com.survey.s2p.databinding.ActivitySurveyDashboardBinding",
        "WelcomeConnectActivity" to "com.survey.s2p.databinding.ActivityWelcomeConnectBinding",
        "RecordingManagementActivity" to "com.survey.s2p.databinding.ActivityRecordingManagementBinding",
        "MainActivity" to "com.survey.s2p.databinding.ActivityMainBinding",
        "WiFiSettingActivity" to "com.survey.s2p.databinding.ActivityWifiSettingBinding",
        "FwUpgradeActivity" to "com.survey.s2p.databinding.ActivityFwUpgradeBinding",
        "ShotActivity" to "com.survey.s2p.databinding.ActivityShotBinding",
        "WorkPlayActivity" to "com.survey.s2p.databinding.ActivityWorkPlayBinding",
        "CaptureActivity" to "com.survey.s2p.databinding.ActivityCaptureBinding",
        "AlbumFragment" to "com.survey.s2p.databinding.FragmentAlbumBinding",
        "ConnectFragment" to "com.survey.s2p.databinding.FragmentConnectBinding",
        "AbilityFragment" to "com.survey.s2p.databinding.FragmentAbilityBinding",
        "ResolutionSettingDialog" to "com.survey.s2p.databinding.DialogCaptureSettingFlowBinding",
        "BleDeviceAdapter" to "com.survey.s2p.databinding.ItemBleDevicesBinding",
        "PickerAdapter" to "com.survey.s2p.databinding.ItemSettingSelectBinding",
        "CaptureModeAdapter" to "com.survey.s2p.databinding.ItemCaptureModeBinding",
        "AlbumAdapter" to "com.survey.s2p.databinding.ItemAlbumBinding"
    )

    private val KNOWN_VIEWMODELS = mapOf(
        "SurveyListActivity" to "com.survey.s2p.ui.connect.ConnectViewModel",
        "SurveyDashboardActivity" to "com.survey.s2p.ui.capture.CaptureViewModel",
        "WelcomeConnectActivity" to "com.survey.s2p.ui.connect.ConnectViewModel",
        "RecordingManagementActivity" to "com.survey.s2p.base.BaseViewModel",
        "MainActivity" to "com.survey.s2p.ui.main.MainViewModel",
        "WiFiSettingActivity" to "com.survey.s2p.ui.wifi.WiFiSettingViewModel",
        "FwUpgradeActivity" to "com.survey.s2p.ui.upgrade.FwUpgradeViewModel",
        "ShotActivity" to "com.survey.s2p.ui.shot.ShotViewModel",
        "WorkPlayActivity" to "com.survey.s2p.ui.play.WorkPlayViewModel",
        "CaptureActivity" to "com.survey.s2p.ui.capture.CaptureViewModel",
        "AlbumFragment" to "com.survey.s2p.ui.album.AlbumViewModel",
        "ConnectFragment" to "com.survey.s2p.ui.connect.ConnectViewModel",
        "AbilityFragment" to "com.survey.s2p.ui.ability.AbilityViewModel",
        "SettingFragment" to "com.survey.s2p.ui.setting.SettingViewModel"
    )

    @Suppress("UNCHECKED_CAST")
    fun <T> createBinding(cls: Class<*>, layoutInflater: LayoutInflater?, index: Int, viewGroup: ViewGroup?): T {
        try {
            val tClass = resolveClass(cls, index, isBinding = true)
            return viewGroup?.let {
                val method = tClass.getMethod(
                    "inflate",
                    LayoutInflater::class.java,
                    ViewGroup::class.java,
                    Boolean::class.javaPrimitiveType
                )
                method.invoke(null, layoutInflater, viewGroup, false) as T
            } ?: run {
                val method = tClass.getMethod("inflate", LayoutInflater::class.java)
                method.invoke(null, layoutInflater) as T
            }
        } catch (e: NoSuchMethodException) {
            throw RuntimeException(e)
        } catch (e: InvocationTargetException) {
            throw RuntimeException(e)
        } catch (e: IllegalAccessException) {
            throw RuntimeException(e)
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : ViewModel> createViewModel(owner: ViewModelStoreOwner, index: Int): T {
        try {
            val tClass = resolveClass(owner.javaClass, index, isBinding = false) as Class<T>
            return ViewModelProvider(owner)[tClass]
        } catch (e: Exception) {
            throw RuntimeException(e.message, e)
        }
    }

    private fun resolveClass(cls: Class<*>, index: Int, isBinding: Boolean): Class<*> {
        // 1. Try safe reflection across superclasses and interfaces
        findGenericTypeClass(cls, index)?.let { return it }

        // 2. Check known registry by class simple name
        val map = if (isBinding) KNOWN_BINDINGS else KNOWN_VIEWMODELS
        map[cls.simpleName]?.let { className ->
            runCatching { Class.forName(className) }.getOrNull()?.let { return it }
        }

        // 3. Dynamic convention fallback for ViewBinding
        if (isBinding) {
            val candidateNames = listOf(
                "com.survey.s2p.databinding.Activity${cls.simpleName}Binding",
                "com.survey.s2p.databinding.Fragment${cls.simpleName}Binding",
                "com.survey.s2p.databinding.Item${cls.simpleName}Binding",
                "com.survey.s2p.databinding.Dialog${cls.simpleName}Binding",
                "com.survey.s2p.databinding.${cls.simpleName}Binding"
            )
            for (name in candidateNames) {
                runCatching { Class.forName(name) }.getOrNull()?.let { return it }
            }
        }

        throw IllegalArgumentException("Cannot resolve generic class argument at index $index for ${cls.name}")
    }

    private fun findGenericTypeClass(cls: Class<*>, index: Int): Class<*>? {
        var current: Class<*>? = cls
        while (current != null && current != Any::class.java) {
            val genericSuper = current.genericSuperclass
            if (genericSuper is ParameterizedType) {
                val actualArgs = genericSuper.actualTypeArguments
                if (index < actualArgs.size) {
                    val resolved = extractClassFromType(actualArgs[index])
                    if (resolved != null) return resolved
                }
            }
            for (iface in current.genericInterfaces) {
                if (iface is ParameterizedType) {
                    val actualArgs = iface.actualTypeArguments
                    if (index < actualArgs.size) {
                        val resolved = extractClassFromType(actualArgs[index])
                        if (resolved != null) return resolved
                    }
                }
            }
            current = current.superclass
        }
        return null
    }

    private fun extractClassFromType(type: Any?): Class<*>? {
        return when (type) {
            is Class<*> -> type
            is ParameterizedType -> type.rawType as? Class<*>
            else -> null
        }
    }
}
