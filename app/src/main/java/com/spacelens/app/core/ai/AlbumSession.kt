package com.spacelens.app.core.ai

/**
 * 一次相册审核会话：分组、三态标记、撤销栈。
 * 只保存标记，不执行删除；删除由 AlbumReviewPage 调 SystemTrash 后回写 TRASHED。
 */
class AlbumSession(
        val groups: List<CandidateGrouper.Group>,
        val scorer: PreferenceScorer,
) {

    enum class State { RECOMMEND, PENDING, KEEP, TRASHED }

    data class Undo(
            val path: String,
            val previous: State,
            val groupIndex: Int,
            val itemIndex: Int,
    )

    private val states = HashMap<String, State>()
    private val undoStack = ArrayDeque<Undo>()
    var groupIndex: Int = 0
        private set
    var itemIndex: Int = 0
        private set

    val groupCount: Int get() = groups.size
    val currentGroup: CandidateGrouper.Group? get() = groups.getOrNull(groupIndex)
    val currentEntry: CandidateGrouper.Entry?
        get() = currentGroup?.entries?.getOrNull(itemIndex)

    fun stateOf(image: AlbumImage): State = states[image.path] ?: State.RECOMMEND

    fun mark(image: AlbumImage, state: State): Boolean {
        val old = stateOf(image)
        if (old == state) return false
        states[image.path] = state
        undoStack.addLast(Undo(image.path, old, groupIndex, itemIndex))
        if (state == State.KEEP) scorer.addNegative(image)
        return true
    }

    fun markTrashed(images: List<AlbumImage>) {
        for (img in images) states[img.path] = State.TRASHED
    }

    fun undo(): Boolean {
        val last = undoStack.removeLastOrNull() ?: return false
        states[last.path] = last.previous
        groupIndex = last.groupIndex.coerceIn(0, (groups.size - 1).coerceAtLeast(0))
        itemIndex = last.itemIndex.coerceIn(0, (currentGroup?.entries?.size ?: 1) - 1)
        return true
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    fun jumpTo(group: Int, item: Int) {
        if (groups.isEmpty()) return
        groupIndex = group.coerceIn(0, groups.size - 1)
        itemIndex = item.coerceIn(0, (groups[groupIndex].entries.size - 1).coerceAtLeast(0))
    }

    fun next(): Boolean {
        val group = currentGroup ?: return false
        if (itemIndex + 1 < group.entries.size) {
            itemIndex++
            return true
        }
        if (groupIndex + 1 < groups.size) {
            groupIndex++
            itemIndex = 0
            return true
        }
        return false
    }

    fun previous(): Boolean {
        if (itemIndex > 0) {
            itemIndex--
            return true
        }
        if (groupIndex > 0) {
            groupIndex--
            itemIndex = (groups[groupIndex].entries.size - 1).coerceAtLeast(0)
            return true
        }
        return false
    }

    fun pending(): List<AlbumImage> {
        val out = ArrayList<AlbumImage>()
        for (g in groups) for (e in g.entries) {
            if (stateOf(e.image) == State.PENDING) out.add(e.image)
        }
        return out
    }

    fun counts(): Map<State, Int> {
        val m = HashMap<State, Int>()
        for (s in State.values()) m[s] = 0
        for (g in groups) for (e in g.entries) {
            val s = stateOf(e.image)
            m[s] = (m[s] ?: 0) + 1
        }
        return m
    }
}
