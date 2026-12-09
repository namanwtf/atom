package atom.device.screen

/**
 * Where each labelled element of the latest screen read was, kept as plain data from either reader (accessibility or
 * the root/Shizuku UI dump), so a tap by id, by coordinates or by area can be checked against [SensitiveTaps] before it
 * happens. Safe from any thread.
 */
internal object TapTargets {
    class Target(val id: String, val box: Box, val label: String)

    @Volatile
    private var targets: List<Target> = emptyList()

    /** Every element of the latest read by id, labelled or not: what a marked screenshot draws ([ScreenMarks]). */
    @Volatile
    var boxes: Map<String, Box> = emptyMap()
        private set

    /** The app of the latest read, for approval prompts ("" when not known). */
    @Volatile
    var app: String = ""
        private set

    /** The latest read's elements: [boxes] by id, [labels] by id (elements without a label are left out). */
    fun remember(boxes: Map<String, Box>, labels: Map<String, String>, app: String?) {
        this.app = app.orEmpty()
        this.boxes = boxes.filterValues { !it.isEmpty }
        targets = boxes.mapNotNull { (id, box) ->
            labels[id]?.takeIf { it.isNotBlank() && !box.isEmpty }?.let { Target(id, box, it) }
        }
    }

    fun clear() {
        targets = emptyList()
        boxes = emptyMap()
        app = ""
    }

    /** The label of element [id] in the latest read, or null. */
    fun labelOf(id: String): String? {
        val key = id.trim().lowercase().removePrefix("#").let { if (it.startsWith("n")) it else "n$it" }
        return targets.firstOrNull { it.id == key }?.label
    }

    /** The label of the smallest labelled element under ([x], [y]), or null. */
    fun labelAt(x: Int, y: Int): String? =
        targets.filter { x >= it.box.left && x < it.box.right && y >= it.box.top && y < it.box.bottom }
            .minByOrNull { it.box.width.toLong() * it.box.height }?.label

    /** Labels of the elements whose centre lies in [area]: what a tap there could hit. */
    fun labelsIn(area: Box): List<String> =
        targets.filter { it.box.centerX in area.left until area.right && it.box.centerY in area.top until area.bottom }.map { it.label }
}
