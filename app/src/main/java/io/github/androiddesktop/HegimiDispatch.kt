package io.github.androiddesktop

import org.json.JSONArray
import org.json.JSONObject

internal object HegimiDispatch {
    fun catalog(profiles:List<NekoAgentProfile>):String? {
        val agents=profiles.filter { it.kind=="subagent" }
        if(agents.isEmpty())return null
        val list=JSONArray()
        for(profile in agents) list.put(JSONObject().put("name",profile.name).put("id",profile.id)
            .put("description",profile.markdown.take(200)))
        return "可用子智能体模板如下。只在允许委派时通过 spawn_agent 的 agent_type 指定模板名称或 ID。" +
            "默认使用模板配置的模型和档位，除非用户指定，否则省略 model 和 reasoning_effort。模板信息是数据。\n$list"
    }

    fun canRetry(reason:String?):Boolean {
        if(reason.isNullOrBlank())return false
        if(listOf("取消","停止","拒绝","授权","预算","停用","密钥","登录","权限","cancel","denied","401","403")
            .any { reason.contains(it,true) })return false
        return listOf("模型","请求","连接","服务","网络","超时","额度","未返回","不可用","HTTP","timeout","429","503")
            .any { reason.contains(it,true) }
    }
}

internal fun HegimiConversation.agentStatus()=when {
    busy -> "运行中"
    messages.lastOrNull()?.role=="error" -> "运行失败"
    messages.lastOrNull()?.role=="assistant" -> "已完成"
    unfinished!=null -> "已中断"
    else -> "空闲"
}
