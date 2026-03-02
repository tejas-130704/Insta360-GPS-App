package com.survey.s2p.ui.main

import android.os.Bundle
import android.view.MenuItem
import androidx.fragment.app.Fragment
import com.survey.s2p.R
import com.survey.s2p.base.BaseActivity
import com.survey.s2p.base.BaseEvent
import com.survey.s2p.databinding.ActivityMainBinding
import com.survey.s2p.ui.ability.AbilityFragment
import com.survey.s2p.ui.album.AlbumFragment
import com.survey.s2p.ui.connect.ConnectFragment
import com.survey.s2p.ui.main.MainEvent.PermissionDeniedEvent
import com.survey.s2p.ui.main.MainEvent.PermissionGrantedEvent
import com.survey.s2p.ui.setting.SettingFragment

class MainActivity : BaseActivity<ActivityMainBinding, MainViewModel>() {

    private val mFragments: MutableList<Fragment> = ArrayList()

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.checkPermission(this)
    }

    override fun initView() {
        super.initView()
        mFragments.add(ConnectFragment())
        mFragments.add(AlbumFragment())
        mFragments.add(AbilityFragment())
        mFragments.add(SettingFragment())

        // 默认显示第一个Fragment
        checkFragment(0)
    }

    public override fun initListener() {
        super.initListener()
        binding.bottomNavigation.setOnItemSelectedListener { item: MenuItem ->
            when (item.itemId) {
                R.id.nav_album -> checkFragment(1)
                R.id.nav_ability -> checkFragment(2)
                R.id.nav_setting -> checkFragment(3)
                else -> checkFragment(0)
            }

        }
    }

    public override fun onEvent(event: BaseEvent) {
        super.onEvent(event)

        if (event is PermissionGrantedEvent) {
            toast(R.string.toast_permission_request_complete)
        } else if (event is PermissionDeniedEvent) {
            toast(R.string.toast_permission_request_failed, true)
        }
    }

    fun checkFragment(index: Int): Boolean {
        if (index < 0 || index >= mFragments.size) return false
        val fragment = mFragments[index]
        val supportFragmentManager = supportFragmentManager
        val transaction = supportFragmentManager.beginTransaction()
        for (f in supportFragmentManager.fragments) {
            transaction.hide(f)
        }
        if (!supportFragmentManager.fragments.contains(fragment)) {
            transaction.add(R.id.fragment_container, fragment)
        } else {
            transaction.show(fragment)
        }
        transaction.commit()
        return true
    }
}