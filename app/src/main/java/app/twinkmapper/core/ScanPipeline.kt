package app.twinkmapper.core

/** Результат скана в виде, готовом для редактора: серый кадр и опорные точки в долях кадра (0..1). */
class ScanOutcome(
    val report: ScanReport,
    val displayArgb: IntArray,
    val width: Int,
    val height: Int,
    val anchors: List<Anchor>,
)

/** Рамка «искать только здесь», доли ширины и высоты кадра после поворота (0..1). */
data class Roi(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
}

object ScanPipeline {
    /**
     * [rotationDeg] — поворот по часовой стрелке, после которого кадр становится «стоячим» (ImageInfo.rotationDegrees).
     * [roi] — если задана, учитываются только скопления внутри рамки.
     */
    fun process(frames: ScanFrames, n: Int, rotationDeg: Int, roi: Roi? = null): ScanOutcome {
        val (w2, h2) = ImageOps.rotatedSize(frames.width, frames.height, rotationDeg)
        var cands = ScanDecoder.decode(frames, n)
        if (roi != null) {
            cands = cands.mapNotNull { c ->
                val kept = c.clusters.filter {
                    val r = ImageOps.rotatePoint(it.x, it.y, frames.width, frames.height, rotationDeg)
                    roi.contains(r.x / w2, r.y / h2)
                }
                if (kept.isEmpty()) null else LedCandidates(c.led, kept)
            }
        }
        val report = ScanResolver.resolve(cands, n)
        val anchors = report.points.map {
            val r = ImageOps.rotatePoint(it.x, it.y, frames.width, frames.height, rotationDeg)
            Anchor(it.led, r.x / w2, r.y / h2, if (it.doubtful) Anchor.DOUBTFUL else Anchor.DETECTED)
        }
        val display = ImageOps.toDisplay(ImageOps.rotateGray(frames.on, frames.width, frames.height, rotationDeg))
        return ScanOutcome(report, display, w2, h2, anchors)
    }
}
