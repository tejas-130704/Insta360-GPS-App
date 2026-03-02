package com.survey.s2p.view.picker

class PickData(
    var enable: Boolean,
    var title: String,
    var currentPosition: Int,
    var options: List<Pair<String, Any>>,
    var onClick: ((data: Any) -> Unit)? = null
)
