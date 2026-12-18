package edu.campus.market

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

@Synchronized
internal fun refreshInbox(session: Session) {
    val user = session.user
    val token = session.token
    if (token.isEmpty()) return
    val rows = Api.call("/inbox", token, null).asJsonArray
    if (session.token != token) return
    val unread = rows.sumOf { it.asJsonObject.get("unread").asInt }
    session.prefs.edit().putString("inbox:" + user, rows.toString())
        .putInt("unread:" + user, unread).apply()
}

class Inbox : Screen() {
    private val items = ArrayList<Any>()
    private var adapter: ThreadsAdapter? = null
    private var refreshing = false
    private var shown: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.inbox)
        val list = v<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        adapter = ThreadsAdapter(this, items)
        list.adapter = adapter
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isEmpty()) return
        render()
        refresh()
    }

    override fun onSignal() {
        refreshBar()
        render()
    }

    private fun render() {
        val saved = session.prefs.getString("inbox:" + session.user, null) ?: return
        if (shown == saved) return
        val first = shown == null && refreshing
        shown = saved
        val rows = try {
            gson.fromJson(saved, Array<Conversation>::class.java)
        } catch (e: Exception) {
            emptyArray<Conversation>()
        }
        items.clear()
        var grouped = false
        for (row in rows) {
            if (!grouped && row.lastAt > 0 && System.currentTimeMillis() - row.lastAt > 30L * 86400000) {
                items.add("1个月以前的消息")
                grouped = true
            }
            items.add(row)
        }
        adapter?.notifyDataSetChanged()
        val empty = v<TextView>(R.id.empty)
        notice(empty, if (items.isEmpty()) "还没有消息\n在商品详情页点「聊一聊」开始对话" else null)
        if (first && items.isNotEmpty()) reveal(v(R.id.list))
    }

    private fun refresh() {
        if (refreshing) return
        refreshing = true
        if (shown == null) notice(v(R.id.empty), "正在加载消息…")
        submit(object : Job<Boolean>() {
            override fun run(): Boolean {
                refreshInbox(session)
                return true
            }

            override fun done(value: Boolean) {
                onSignal()
                refreshing = false
            }

            override fun failed(message: String) {
                refreshing = false
                if (items.isEmpty()) notice(v(R.id.empty), "加载失败，点击重试", ::refresh)
                else toast("消息刷新失败，继续显示已加载会话")
            }
        })
    }
}
