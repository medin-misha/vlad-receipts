import dev.vlad.receipts.Quality
import dev.vlad.receipts.Sharpness
import dev.vlad.receipts.receiptCrop
import dev.vlad.receipts.toLumaInPlace
import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.*
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val pine = Color(0x125844)
private val ink = Color(0x142D26)
private val paper = Color(0xF7F8F3)
private data class Preview(val original: BufferedImage, val image: BufferedImage, val status: String)

private fun process(file: File): Preview {
    val source = ImageIO.createImageInputStream(file).use { stream ->
        val reader = ImageIO.getImageReaders(stream).asSequence().firstOrNull()
            ?: error("Choose a JPEG or PNG image")
        try {
            reader.input = stream
            val step = max(1, max(reader.getWidth(0), reader.getHeight(0)) / Sharpness.SAMPLE_SIZE)
            reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) })
        } finally {
            reader.dispose()
        }
    }
    val scale = min(1.0, Sharpness.SAMPLE_SIZE.toDouble() / max(source.width, source.height))
    val w = max(1, (source.width * scale).roundToInt())
    val h = max(1, (source.height * scale).roundToInt())
    val original = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    original.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        drawImage(source, 0, 0, w, h, null)
        dispose()
    }
    val gray = original.getRGB(0, 0, w, h, null, 0, w).toLumaInPlace()
    val status = when (Sharpness.check(gray, w, h)) {
        Quality.CLEAR -> "Photo is clear"
        Quality.BLURRY -> "Blurry photo"
        Quality.DARK -> "Too dark"
        Quality.BRIGHT -> "Too bright"
        Quality.TOO_SMALL -> "Photo too small"
        else -> "Not enough detail"
    }
    val crop = receiptCrop(gray, w, h)
    val image = if (crop == null) original else {
        val box = crop.bounds
        BufferedImage(box.width, box.height, BufferedImage.TYPE_INT_RGB).apply {
            createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                translate(-box.left, -box.top)
                rotate(crop.angle)
                drawImage(original, 0, 0, null)
                dispose()
            }
        }
    }
    return Preview(original, image, "$status    ·    Preview $w × $h → ${image.width} × ${image.height} px")
}

private class PhotoPane(private val title: String) : JPanel() {
    var photo: BufferedImage? = null
    init { isOpaque = false }

    override fun paintComponent(graphics: Graphics) {
        super.paintComponent(graphics)
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.color = ink
        g.font = font.deriveFont(Font.BOLD, 17f)
        g.drawString(title, 4, 21)
        g.color = Color(0xE3EAE4)
        g.fillRoundRect(0, 36, width, height - 36, 24, 24)
        photo?.let { image ->
            val ratio = min((width - 32.0) / image.width, (height - 68.0) / image.height)
            val w = (ratio * image.width).roundToInt()
            val h = (ratio * image.height).roundToInt()
            g.translate((width - w) / 2, (height + 36 - h) / 2)
            g.drawImage(image, 0, 0, w, h, null)
        }
        g.dispose()
    }
}

private class PreviewPanel(sample: File) : JPanel(BorderLayout(0, 18)) {
    private val original = PhotoPane("Full frame")
    private val pane = PhotoPane("Result")
    private val status = JLabel("Opening photo…")
    private var generation = 0

    init {
        background = paper
        border = BorderFactory.createEmptyBorder(20, 26, 22, 26)
        val header = JPanel(BorderLayout()).apply { isOpaque = false }
        header.add(JLabel("Receipt preview").apply {
            foreground = ink
            font = font.deriveFont(Font.BOLD, 25f)
        }, BorderLayout.WEST)
        header.add(JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            isOpaque = false
            add(JButton("Sample").apply { addActionListener { load(sample) } })
            add(JButton("Open photo…").apply {
                addActionListener {
                    val dialog = FileDialog(SwingUtilities.getWindowAncestor(this) as Frame, "Choose a receipt")
                    dialog.isVisible = true
                    dialog.files.firstOrNull()?.let { load(it) }
                    dialog.dispose()
                }
            })
        }, BorderLayout.EAST)
        add(header, BorderLayout.NORTH)
        add(JPanel(GridLayout(1, 2, 16, 0)).apply {
            isOpaque = false
            add(original)
            add(pane)
        }, BorderLayout.CENTER)
        add(status.apply { foreground = pine; font = font.deriveFont(Font.BOLD, 15f) }, BorderLayout.SOUTH)
        transferHandler = object : TransferHandler() {
            override fun canImport(support: TransferSupport) = support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
            override fun importData(support: TransferSupport): Boolean {
                if (!canImport(support)) return false
                val files = support.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<*>
                val file = files.firstOrNull() as? File ?: return false
                load(file)
                return true
            }
        }
    }

    fun showImage(result: Preview) {
        original.photo = result.original
        pane.photo = result.image
        status.text = result.status
        repaint()
    }

    fun load(file: File) {
        val id = ++generation
        status.text = "Processing photo…"
        object : SwingWorker<Preview, Unit>() {
            override fun doInBackground() = process(file)
            override fun done() {
                if (id != generation) return
                try { showImage(get()) }
                catch (_: Exception) {
                    original.photo = null
                    pane.photo = null
                    status.text = "Could not open this file. Choose a JPEG or PNG image."
                    repaint()
                }
            }
        }.execute()
    }
}

fun main(args: Array<String>) {
    val sample = File(args[0])
    val render = args.getOrNull(1) == "--render"
    val input = args.getOrNull(if (render) 2 else 1)?.let(::File) ?: sample
    if (render) {
        System.setProperty("java.awt.headless", "true")
        val result = process(input)
        val view = PreviewPanel(sample)
        view.showImage(result)
        view.setSize(1050, 830)
        fun layoutAll(component: Container) {
            component.doLayout()
            component.components.filterIsInstance<Container>().forEach(::layoutAll)
        }
        layoutAll(view)
        val screen = BufferedImage(view.width, view.height, BufferedImage.TYPE_INT_RGB)
        screen.createGraphics().apply { view.printAll(this); dispose() }
        ImageIO.write(screen, "png", File(args[3]))
        println(result.status)
        kotlin.system.exitProcess(0)
    }
    SwingUtilities.invokeLater {
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
        val panel = PreviewPanel(sample)
        JFrame("Receipts — Local preview").apply {
            defaultCloseOperation = JFrame.EXIT_ON_CLOSE
            contentPane = panel
            minimumSize = Dimension(670, 440)
            setSize(1000, 740)
            setLocationRelativeTo(null)
            isVisible = true
        }
        panel.load(input)
    }
}
