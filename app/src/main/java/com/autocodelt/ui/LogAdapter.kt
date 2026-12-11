package com.autocodelt.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.autocodelt.R
import com.autocodelt.data.CodeEntity
import com.autocodelt.data.CodeStatus
import com.autocodelt.data.Exporter
import com.autocodelt.databinding.ItemLogBinding

class LogAdapter : ListAdapter<CodeEntity, LogAdapter.VH>(Diff) {

    class VH(val b: ItemLogBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = getItem(position)
        val ctx = holder.itemView.context
        holder.b.tvIndex.text = "${c.position + 1}"
        holder.b.tvCode.text = c.code
        holder.b.tvState.text = Exporter.statusLabel(c.status)
        val color = when (c.status) {
            CodeStatus.SUCCESS -> R.color.ok
            CodeStatus.FAILED -> R.color.fail
            CodeStatus.UNCERTAIN, CodeStatus.PROCESSING -> R.color.warn
            else -> R.color.muted
        }
        holder.b.tvState.setTextColor(ContextCompat.getColor(ctx, color))
        holder.b.tvResult.text = c.result
        holder.b.tvResult.visibility = if (c.result.isBlank()) View.GONE else View.VISIBLE
    }

    private object Diff : DiffUtil.ItemCallback<CodeEntity>() {
        override fun areItemsTheSame(a: CodeEntity, b: CodeEntity) = a.id == b.id
        override fun areContentsTheSame(a: CodeEntity, b: CodeEntity) = a == b
    }
}
