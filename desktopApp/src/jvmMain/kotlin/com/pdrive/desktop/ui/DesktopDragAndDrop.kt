package com.pdrive.desktop.ui

import java.awt.Component
import java.awt.Container
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.dnd.DropTargetEvent
import java.awt.event.ContainerAdapter
import java.awt.event.ContainerEvent
import java.io.File
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

/**
 * Installs a native AWT DropTarget recursively on the Compose Desktop window and its child
 * components so users can drag files or folders directly from Windows File Explorer into
 * Personal Cloud Drive, including clean listener cleanup on dispose.
 */
object DesktopDragAndDrop {

    fun installFileDropTarget(
        component: Component,
        onDragHoverChange: (Boolean) -> Unit,
        onEntriesDropped: (List<File>) -> Unit
    ): () -> Unit {
        val uriListFlavor = runCatching { DataFlavor("text/uri-list;class=java.lang.String") }.getOrNull()

        fun extractDroppedFiles(transferable: java.awt.datatransfer.Transferable): List<File> {
            if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                @Suppress("UNCHECKED_CAST")
                val rawList = transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                return rawList.orEmpty().filter { it.exists() && it.canRead() }
            }
            if (uriListFlavor != null && transferable.isDataFlavorSupported(uriListFlavor)) {
                val rawText = runCatching { transferable.getTransferData(uriListFlavor) as? String }.getOrNull().orEmpty()
                return parseUriListFiles(rawText)
            }
            return emptyList()
        }

        val adapter = object : DropTargetAdapter() {
            private fun acceptIfSupported(dtde: DropTargetDragEvent): Boolean {
                val supported = dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor) ||
                    (uriListFlavor != null && dtde.isDataFlavorSupported(uriListFlavor))
                return if (supported) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY)
                    onDragHoverChange(true)
                    true
                } else {
                    dtde.rejectDrag()
                    false
                }
            }

            override fun dragEnter(dtde: DropTargetDragEvent) {
                acceptIfSupported(dtde)
            }

            override fun dragOver(dtde: DropTargetDragEvent) {
                acceptIfSupported(dtde)
            }

            override fun dragExit(dte: DropTargetEvent) {
                onDragHoverChange(false)
            }

            override fun drop(dtde: DropTargetDropEvent) {
                onDragHoverChange(false)
                val supported = dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor) ||
                    (uriListFlavor != null && dtde.isDataFlavorSupported(uriListFlavor))
                if (!supported) {
                    dtde.rejectDrop()
                    return
                }
                dtde.acceptDrop(DnDConstants.ACTION_COPY)
                val dropped = runCatching { extractDroppedFiles(dtde.transferable) }.getOrDefault(emptyList())
                dtde.dropComplete(dropped.isNotEmpty())
                if (dropped.isNotEmpty()) {
                    onEntriesDropped(dropped)
                }
            }
        }

        val attachedContainers = mutableListOf<Pair<Container, ContainerAdapter>>()
        val attachedComponents = mutableListOf<Component>()

        fun attachRecursively(target: Component) {
            if (target in attachedComponents) return
            attachedComponents.add(target)
            target.dropTarget = DropTarget(target, DnDConstants.ACTION_COPY, adapter, true)
            if (target is Container) {
                val listener = object : ContainerAdapter() {
                    override fun componentAdded(e: ContainerEvent) {
                        attachRecursively(e.child)
                    }
                }
                target.addContainerListener(listener)
                attachedContainers.add(target to listener)
                for (child in target.components) {
                    attachRecursively(child)
                }
            }
        }

        attachRecursively(component)

        return {
            for ((container, listener) in attachedContainers) {
                container.removeContainerListener(listener)
            }
            for (comp in attachedComponents) {
                comp.dropTarget = null
            }
            attachedContainers.clear()
            attachedComponents.clear()
        }
    }

    private fun parseUriListFiles(rawText: String): List<File> =
        rawText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                runCatching {
                    val uri = java.net.URI(line)
                    if (uri.scheme.equals("file", ignoreCase = true)) File(uri) else null
                }.getOrNull()
            }
            .filter { it.exists() && it.canRead() }
            .toList()

    /**
     * Reads files/folders copied to the clipboard (Ctrl+C in Windows Explorer or Linux Thunar/Nautilus/Dolphin).
     */
    fun readClipboardFiles(): List<File> {
        return runCatching<List<File>> {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            if (clipboard.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)) {
                @Suppress("UNCHECKED_CAST")
                val list = clipboard.getData(DataFlavor.javaFileListFlavor) as? List<File>
                return@runCatching list.orEmpty().filter { it.exists() && it.canRead() }
            }
            val uriListFlavor = runCatching { DataFlavor("text/uri-list;class=java.lang.String") }.getOrNull()
            if (uriListFlavor != null && clipboard.isDataFlavorAvailable(uriListFlavor)) {
                val raw = clipboard.getData(uriListFlavor) as? String ?: return@runCatching emptyList()
                return@runCatching parseUriListFiles(raw)
            }
            emptyList()
        }.getOrDefault(emptyList())
    }

    /**
     * Reveals a downloaded file or folder in Windows File Explorer or Linux file manager (`xdg-open`).
     */
    fun revealInExplorer(path: String) {
        val file = File(path)
        runCatching {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            if (file.exists() && os.contains("win")) {
                ProcessBuilder("explorer.exe", "/select,${file.absolutePath}").start()
            } else if (os.contains("linux")) {
                val dir = if (file.isDirectory) file else file.parentFile
                if (dir != null && dir.exists()) ProcessBuilder("xdg-open", dir.absolutePath).start()
            } else if (Desktop.isDesktopSupported()) {
                val dir = if (file.isDirectory) file else file.parentFile
                if (dir != null && dir.exists()) Desktop.getDesktop().open(dir)
            }
        }
    }

    /**
     * Expands dropped directories into individual readable files (retained for compatibility).
     */
    fun flattenFiles(entry: File): List<File> {
        if (!entry.exists()) return emptyList()
        if (entry.isFile) return listOf(entry)
        if (entry.isDirectory) {
            return entry.walkTopDown()
                .filter { it.isFile && it.canRead() }
                .toList()
        }
        return emptyList()
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("win")

    private fun isLinux(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("linux")

    private fun runZenity(vararg args: String): List<String>? {
        return runCatching {
            val proc = ProcessBuilder("zenity", *args).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val code = proc.waitFor()
            if (code == 0) out.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            else if (code == 1) emptyList() // user cancelled
            else null
        }.getOrNull()
    }

    private fun defaultInitialDirectory(): File {
        val home = File(System.getProperty("user.home"))
        val downloads = File(home, "Downloads")
        return when {
            downloads.isDirectory -> downloads
            home.isDirectory -> home
            else -> File(".")
        }
    }

    private fun runWindowsDialogPowerShell(script: String): List<String>? {
        return runCatching {
            val process = ProcessBuilder(
                "powershell.exe",
                "-NoProfile",
                "-STA",
                "-NonInteractive",
                "-Command",
                script
            ).redirectErrorStream(false).start()
            val out = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val code = process.waitFor()
            if (code != 0) return null
            out.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        }.getOrNull()
    }

    private fun psQuote(value: String): String = "'" + value.replace("'", "''") + "'"

    /**
     * Extracts `/crypdrive.ico` from resources once so native Windows 11 dialogs show the real
     * CrypDrive logo in the title bar instead of a generic placeholder box icon.
     */
    private fun resolveDialogIconPath(): String? {
        if (!isWindows()) return null
        return runCatching {
            val localAppData = System.getenv("LOCALAPPDATA") ?: System.getProperty("java.io.tmpdir")
            val dir = File(localAppData, "CrypDriveData").also { it.mkdirs() }
            val target = File(dir, "crypdrive.ico")
            if (!target.isFile || target.length() == 0L) {
                DesktopDragAndDrop::class.java.getResourceAsStream("/crypdrive.ico")?.use { inp ->
                    target.outputStream().use { out -> inp.copyTo(out) }
                }
            }
            target.takeIf { it.isFile && it.length() > 0L }?.absolutePath
        }.getOrNull()
    }

    private fun buildOwnerSnippet(iconPath: String?): String {
        val iconLine = if (iconPath != null) {
            """
            if (Test-Path -LiteralPath ${psQuote(iconPath)}) {
                ${'$'}owner.Icon = New-Object System.Drawing.Icon(${psQuote(iconPath)})
            }
            """.trimIndent()
        } else ""
        return """
            Add-Type -AssemblyName System.Drawing
            ${'$'}owner = New-Object System.Windows.Forms.Form
            ${'$'}owner.Text = 'CrypDrive'
            ${'$'}owner.ShowInTaskbar = ${'$'}false
            ${'$'}owner.StartPosition = 'CenterScreen'
            ${'$'}owner.FormBorderStyle = 'FixedSingle'
            ${'$'}owner.Size = New-Object System.Drawing.Size(1, 1)
            ${'$'}owner.Opacity = 0
            ${'$'}owner.TopMost = ${'$'}true
            $iconLine
            ${'$'}null = ${'$'}owner.Handle
        """.trimIndent()
    }

    /**
     * Opens the modern Windows 11 Explorer file picker (via WinForms Common Item Dialog with
     * AutoUpgradeEnabled), starting in Downloads/Home instead of the app install folder.
     */
    fun pickFilesForUpload(parent: Frame?): List<File> {
        val startDir = defaultInitialDirectory().absolutePath
        val iconPath = resolveDialogIconPath()
        if (isWindows()) {
            val script = """
                [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
                Add-Type -AssemblyName System.Windows.Forms
                [System.Windows.Forms.Application]::EnableVisualStyles()
                ${buildOwnerSnippet(iconPath)}
                ${'$'}dlg = New-Object System.Windows.Forms.OpenFileDialog
                ${'$'}dlg.Title = 'Select files to upload'
                ${'$'}dlg.InitialDirectory = ${psQuote(startDir)}
                ${'$'}dlg.Multiselect = ${'$'}true
                ${'$'}dlg.AutoUpgradeEnabled = ${'$'}true
                ${'$'}dlg.Filter = 'All files (*.*)|*.*'
                if (${'$'}dlg.ShowDialog(${'$'}owner) -eq [System.Windows.Forms.DialogResult]::OK) {
                    ${'$'}dlg.FileNames | ForEach-Object { [Console]::Out.WriteLine(${'$'}_) }
                }
                ${'$'}owner.Dispose()
            """.trimIndent()
            val result = runWindowsDialogPowerShell(script)
            if (result != null) {
                return result.map(::File).filter { it.isFile }
            }
        } else if (isLinux()) {
            val z = runZenity(
                "--file-selection",
                "--multiple",
                "--separator=\n",
                "--title=Select files to upload",
                "--filename=$startDir/"
            )
            if (z != null) return z.map(::File).filter { it.isFile }
        }
        val dialog = FileDialog(parent, "Select files to upload", FileDialog.LOAD).apply {
            directory = startDir
            isMultipleMode = true
            isVisible = true
        }
        return dialog.files?.filter { it.isFile }?.toList().orEmpty()
    }

    /**
     * Opens a modern Windows folder picker (defaults to Downloads/Home) for uploading a folder,
     * downloading a folder, or exporting all files.
     */
    fun pickFolder(parent: Frame?, title: String = "Select folder"): File? {
        val startDir = defaultInitialDirectory().absolutePath
        val iconPath = resolveDialogIconPath()
        if (isWindows()) {
            // Standard WinForms OpenFileDialog with ValidateNames=false gives the modern Windows 11
            // Explorer dialog (Quick Access, OneDrive, Address Bar) instead of the legacy tree dialog.
            val script = """
                [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
                Add-Type -AssemblyName System.Windows.Forms
                [System.Windows.Forms.Application]::EnableVisualStyles()
                ${buildOwnerSnippet(iconPath)}
                ${'$'}dlg = New-Object System.Windows.Forms.OpenFileDialog
                ${'$'}dlg.Title = ${psQuote(title)}
                ${'$'}dlg.InitialDirectory = ${psQuote(startDir)}
                ${'$'}dlg.AutoUpgradeEnabled = ${'$'}true
                ${'$'}dlg.ValidateNames = ${'$'}false
                ${'$'}dlg.CheckFileExists = ${'$'}false
                ${'$'}dlg.CheckPathExists = ${'$'}true
                ${'$'}dlg.FileName = 'Select this folder'
                if (${'$'}dlg.ShowDialog(${'$'}owner) -eq [System.Windows.Forms.DialogResult]::OK) {
                    ${'$'}picked = Split-Path -Path ${'$'}dlg.FileName -Parent
                    if (Test-Path -LiteralPath ${'$'}picked -PathType Container) {
                        [Console]::Out.WriteLine(${'$'}picked)
                    }
                }
                ${'$'}owner.Dispose()
            """.trimIndent()
            val result = runWindowsDialogPowerShell(script)
            if (result != null) {
                return result.firstOrNull()?.let(::File)?.takeIf { it.isDirectory }
            }
        } else if (isLinux()) {
            val z = runZenity(
                "--file-selection",
                "--directory",
                "--title=$title",
                "--filename=$startDir/"
            )
            if (z != null) return z.firstOrNull()?.let(::File)?.takeIf { it.isDirectory }
        }
        var selected: File? = null
        val show = Runnable {
            val chooser = JFileChooser(defaultInitialDirectory()).apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isAcceptAllFileFilterUsed = false
            }
            if (chooser.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) {
                selected = chooser.selectedFile?.takeIf { it.isDirectory }
            }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            show.run()
        } else {
            SwingUtilities.invokeAndWait(show)
        }
        return selected
    }

    fun pickFolderForUpload(parent: Frame?): File? = pickFolder(parent, "Select folder to upload")

    /**
     * Opens the modern Windows 11 Save File dialog defaulting to Downloads/Home.
     */
    fun pickSaveLocation(parent: Frame?, defaultFileName: String): File? {
        val safeDefault = com.pdrive.shared.security.PathSanitizer.sanitizeFileName(defaultFileName)
        val startDir = defaultInitialDirectory().absolutePath
        val iconPath = resolveDialogIconPath()
        if (isWindows()) {
            val script = """
                [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
                Add-Type -AssemblyName System.Windows.Forms
                [System.Windows.Forms.Application]::EnableVisualStyles()
                ${buildOwnerSnippet(iconPath)}
                ${'$'}dlg = New-Object System.Windows.Forms.SaveFileDialog
                ${'$'}dlg.Title = 'Save decrypted file'
                ${'$'}dlg.InitialDirectory = ${psQuote(startDir)}
                ${'$'}dlg.FileName = ${psQuote(safeDefault)}
                ${'$'}dlg.AutoUpgradeEnabled = ${'$'}true
                ${'$'}dlg.OverwritePrompt = ${'$'}true
                ${'$'}dlg.Filter = 'All files (*.*)|*.*'
                if (${'$'}dlg.ShowDialog(${'$'}owner) -eq [System.Windows.Forms.DialogResult]::OK) {
                    [Console]::Out.WriteLine(${'$'}dlg.FileName)
                }
                ${'$'}owner.Dispose()
            """.trimIndent()
            val result = runWindowsDialogPowerShell(script)
            if (result != null) {
                val picked = result.firstOrNull()?.let(::File) ?: return null
                val dir = picked.parentFile ?: return null
                return com.pdrive.shared.security.PathSanitizer.safeChildFile(dir, picked.name)
            }
        } else if (isLinux()) {
            val z = runZenity(
                "--file-selection",
                "--save",
                "--confirm-overwrite",
                "--title=Save decrypted file",
                "--filename=${File(startDir, safeDefault).absolutePath}"
            )
            if (z != null) {
                val picked = z.firstOrNull()?.let(::File) ?: return null
                val dir = picked.parentFile ?: return null
                return com.pdrive.shared.security.PathSanitizer.safeChildFile(dir, picked.name)
            }
        }
        val dialog = FileDialog(parent, "Save decrypted file", FileDialog.SAVE).apply {
            directory = startDir
            file = safeDefault
            isVisible = true
        }
        val dir = dialog.directory ?: return null
        val name = dialog.file ?: return null
        return com.pdrive.shared.security.PathSanitizer.safeChildFile(File(dir), name)
    }
}
