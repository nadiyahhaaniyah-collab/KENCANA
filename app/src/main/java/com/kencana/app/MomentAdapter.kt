package com.kencana.app

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView

class MomentAdapter(
    private val onClick: (Moment) -> Unit,
    private val onMore: (Moment, View) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<MomentAdapter.ViewHolder>() {

    private var items: List<Moment> = emptyList()

    fun submit(list: List<Moment>) {
        items = list
        notifyDataSetChanged()
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.ivThumb)
        val colorDot: View = view.findViewById(R.id.vColorDot)
        val more: View = view.findViewById(R.id.btnItemMore)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_moment, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val moment = items[position]
        PhotoLoader.load(moment.photo.absolutePath, 360, holder.image)
        holder.itemView.setOnClickListener { onClick(moment) }
        holder.more.setOnClickListener { onMore(moment, it) }

        // Titik warna kecil untuk foto Color Hunt
        val hunt = if (moment.source == MomentStore.SOURCE_COLOR_HUNT ||
            moment.source == MomentStore.SOURCE_FRIENDS_HUNT
        ) {
            HuntColors.find(moment.colorKey)
        } else {
            null
        }
        if (hunt != null) {
            val context = holder.itemView.context
            val density = context.resources.displayMetrics.density
            val dot = context.getDrawable(R.drawable.bg_dot)!!.mutate() as GradientDrawable
            dot.setColor(context.getColor(hunt.color))
            dot.setStroke((2 * density).toInt(), context.getColor(R.color.soft_white))
            holder.colorDot.background = dot
            holder.colorDot.visibility = View.VISIBLE
        } else {
            holder.colorDot.visibility = View.GONE
        }
    }

    override fun getItemCount(): Int = items.size
}