package com.pdrive.desktop.ui

import java.awt.Component
import java.awt.FileDialog
import java.awt.Frame
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.dnd.DropTargetEvent
import java.io.File

/**
 * Installs a native AWT DropTarget on the Compose Desktop window so users can drag
 * files or folders directly from Windows File Explorer into Personal Cloud Drive.
 */
object DesktopDragAndDrop {

    fun installFileDropTarget(
        component: Component,
        onDragHoverChange: (Boolean) -> Unit,
        onFilesDropped: (List<File>) -> Unit
    ) {
        component.dropTarget = DropTarget(
            component,
            DnDConstants.ACTION_COPY,
            object : DropTargetAdapter() {
                override fun dragEnter(dtde: DropTargetDragEvent) {
                    if (dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        dtde.acceptDrag(DnDConstants.ACTION_COPY)
                        onDragHoverChange(true)
                    } else {
                        dtde.rejectDrag()
                    }
                }

                override fun dragExit(dte: DropTargetEvent) {
                    onDragHoverChange(false)
                }

                override fun drop(dtde: DropTargetDropEvent) {
                    onDragHoverChange(false)
                    if (!dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        dtde.rejectDrop()
                        return
                    }
                    dtde.acceptDrop(DnDConstants.ACTION_COPY)
                    val dropped = runCatching {
                        @Suppress("UNCHECKED_CAST")
                        val rawList = dtde.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                        rawList.orEmpty().flatMap { flattenFiles(it) }
                    }.getOrDefault(emptyList())
                    dtde.dropComplete(dropped.isNotEmpty())
                    if (dropped.isNotEmpty()) {
                        onFilesDropped(dropped)
                    }
                }
            },
            true
        )
    }

    /**
     * Expands dropped directories into individual readable files (skipping hidden/unreadable entries).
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

    /**
     * Opens the native Windows file picker for selecting one or multiple files to upload.
     */
    fun pickFilesForUpload(parent: Frame?): List<File> {
        val dialog = FileDialog(parent, "Select files to upload", FileDialog.LOAD).apply {
            isMultipleMode = true
            isVisible = true
        }
        return dialog.files?.filter { it.isFile }?.toList().orEmpty()
    }

    /**
     * Opens the native Windows save dialog for choosing where to save a decrypted download.
     */
    fun pickSaveLocation(parent: Frame?, defaultFileName: String): File? {
        val safeDefault = com.pdrive.shared.security.PathSanitizer.sanitizeFileName(defaultFileName)
        val dialog = FileDialog(parent, "Save decrypted file", FileDialog.SAVE).apply {
            file = safeDefault
            isVisible = true
        }
        val dir = dialog.directory ?: return null
        val name = dialog.file ?: return null
        return com.pdrive.shared.security.PathSanitizer.safeChildFile(File(dir), name)
    }
}
