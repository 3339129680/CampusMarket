package edu.campus.market

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

class ConnectionsPage : TradePage() {
    private val owner by lazy { intent.getStringExtra("name").orEmpty() }
    private val followers by lazy { intent.getBooleanExtra("followers", false) }
    private val people = PeopleAdapter()
    private lateinit var list: RecyclerView
    private lateinit var hint: TextView
    private var loading = false
    private var nextOffset = 0
    private var more = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        startPage(if (followers) "粉丝" else "关注")
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ConnectionsPage)
            adapter = people
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val last = (rv.layoutManager as LinearLayoutManager).findLastVisibleItemPosition()
                    if (more && last >= people.itemCount - 5) load(false)
                }
            })
        }
        body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        hint = status()
        list.visibility = View.GONE
    }

    override fun onResume() {
        super.onResume()
        if (session.token.isNotEmpty()) load(true)
    }

    private fun load(refresh: Boolean) {
        if (loading) return
        loading = true
        more = false
        val token = session.token
        val offset = if (refresh) 0 else nextOffset
        val through = if (refresh) nextOffset else 0
        notice(hint, if (people.itemCount == 0) "正在加载…" else if (!refresh) "正在加载更多…" else null)
        submit(object : Job<ConnectionPage>() {
            override fun run(): ConnectionPage {
                // 从主页返回时更新已加载的范围，取消关注后仍可保持滚动位置。
                val rows = ArrayList<ProfilePerson>()
                var page: ConnectionPage
                do {
                    page = Api.connections(token, owner, followers, offset + rows.size)
                    rows.addAll(page.items)
                } while (page.more && page.items.isNotEmpty() && rows.size < through)
                return ConnectionPage(rows, page.more)
            }

            override fun done(value: ConnectionPage) {
                if (session.token != token) return finish()
                nextOffset = offset + value.items.size
                val previous = if (refresh) emptyList() else people.currentList
                val result = (previous + value.items).distinctBy { it.name }
                more = value.more && value.items.isNotEmpty()
                loading = false
                list.visibility = if (result.isEmpty()) View.GONE else View.VISIBLE
                people.submitList(result)
                notice(hint, when {
                    result.isNotEmpty() -> null
                    followers -> "暂无粉丝"
                    else -> "暂未关注任何人"
                })
            }

            override fun failed(message: String) {
                loading = false
                notice(hint, "加载失败，点击重试") { load(refresh) }
            }
        })
    }

    private class PersonRow(view: View) : RecyclerView.ViewHolder(view) {
        val photo: ImageView = view.findViewById(R.id.avatar)
        val title: TextView = view.findViewById(R.id.nickname)
        val account: TextView = view.findViewById(R.id.accountName)
    }

    private inner class PeopleAdapter : ListAdapter<ProfilePerson, PersonRow>(
        object : DiffUtil.ItemCallback<ProfilePerson>() {
            override fun areItemsTheSame(oldItem: ProfilePerson, newItem: ProfilePerson) = oldItem.name == newItem.name
            override fun areContentsTheSame(oldItem: ProfilePerson, newItem: ProfilePerson) = oldItem == newItem
        }
    ) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PersonRow =
            PersonRow(layoutInflater.inflate(R.layout.row_connection, parent, false))

        override fun onBindViewHolder(holder: PersonRow, position: Int) {
            val person = getItem(position)
            val display = person.nickname?.takeIf { it.isNotBlank() } ?: person.name
            avatar(holder.photo, person.name)
            holder.title.text = display
            holder.account.text = "@" + person.name
            holder.account.visibility = if (display == person.name) View.GONE else View.VISIBLE
            holder.itemView.setOnClickListener {
                startActivity(Intent(this@ConnectionsPage, UserProfile::class.java).putExtra("name", person.name))
            }
        }
    }
}
