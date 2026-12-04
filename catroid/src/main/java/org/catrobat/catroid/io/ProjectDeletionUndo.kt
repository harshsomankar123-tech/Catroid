/*
 * Catroid: An on-device visual programming system for Android devices
 * Copyright (C) 2010-2026 The Catrobat Team
 * (<http://developer.catrobat.org/credits>)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * An additional term exception under section 7 of the GNU Affero
 * General Public License, version 3, is available at
 * http://developer.catrobat.org/license_additional_term
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.catrobat.catroid.io

import android.util.Log
import org.catrobat.catroid.common.Constants
import org.catrobat.catroid.common.FlavoredConstants
import org.catrobat.catroid.content.backwardcompatibility.ProjectMetaDataParser
import org.catrobat.catroid.ui.recyclerview.util.UniqueNameProvider
import org.catrobat.catroid.utils.FileMetaDataExtractor
import java.io.File
import java.io.IOException

/**
 * Keeps the projects removed by the last delete action so that they can be restored.
 *
 * Every deleted project is moved (not copied) into its own folder below [undoDirectory],
 * together with a small file that remembers its "downloaded project" flag.
 * Starting a new delete action replaces the previous backups.
 */
class ProjectDeletionUndo(
    private val rootDirectory: File = FlavoredConstants.DEFAULT_ROOT_DIRECTORY
) {
    val undoDirectory: File
        get() = File(rootDirectory, UNDO_DIRECTORY_NAME)

    fun hasBackups(): Boolean = backupDirectories().isNotEmpty()

    fun clear() {
        try {
            if (undoDirectory.exists()) {
                StorageOperations.deleteDir(undoDirectory)
            }
        } catch (e: IOException) {
            Log.e(TAG, "Cannot clear deleted project backups.", e)
        }
    }

    /**
     * Moves [projectDirectory] into the undo folder. Afterwards the project is no longer
     * in the project root, so this is the deletion itself.
     *
     * @param downloadedProjectFlag the value from ProjectManager's downloaded-projects map,
     * or null when the project was not downloaded.
     * @throws IOException when the project could not be moved. If the project was copied
     * but the original could not be fully removed, the backup is kept.
     */
    @Throws(IOException::class)
    fun moveToBackup(projectDirectory: File, downloadedProjectFlag: Boolean?) {
        if (!undoDirectory.isDirectory && !undoDirectory.mkdirs()) {
            throw IOException("Cannot create $undoDirectory")
        }
        val backupDirectory = File(undoDirectory, projectDirectory.name)
        if (backupDirectory.exists()) {
            StorageOperations.deleteDir(backupDirectory)
        }
        writeDownloadedFlag(backupDirectory, downloadedProjectFlag)
        if (!projectDirectory.renameTo(backupDirectory)) {
            StorageOperations.copyDir(projectDirectory, backupDirectory)
            StorageOperations.deleteDir(projectDirectory)
        }
    }

    /**
     * Moves every backup back into the project root. Restored projects whose name is
     * already in [existingProjectNames] (or whose folder already exists) get a unique name.
     *
     * @return the projects that were restored. Backups that failed stay in the undo folder.
     */
    fun restoreAll(existingProjectNames: List<String>): List<RestoredProject> {
        val usedNames = existingProjectNames.toMutableList()
        val restored = mutableListOf<RestoredProject>()
        for (backupDirectory in backupDirectories()) {
            try {
                val restoredProject = restore(backupDirectory, usedNames)
                usedNames.add(restoredProject.name)
                restored.add(restoredProject)
            } catch (e: IOException) {
                Log.e(TAG, "Cannot restore deleted project $backupDirectory.", e)
            }
        }
        if (!hasBackups()) {
            clear()
        }
        return restored
    }

    @Throws(IOException::class)
    private fun restore(backupDirectory: File, usedNames: List<String>): RestoredProject {
        val originalName = ProjectMetaDataParser(
            File(backupDirectory, Constants.CODE_XML_FILE_NAME)
        ).projectMetaData.name

        val nameProvider = UniqueNameProvider()
        val scope = usedNames.toMutableList()
        var destinationName = nameProvider.getUniqueName(originalName, scope)
        var destinationDirectory = projectDirectoryFor(destinationName)
        while (destinationDirectory.exists()) {
            scope.add(destinationName)
            destinationName = nameProvider.getUniqueName(originalName, scope)
            destinationDirectory = projectDirectoryFor(destinationName)
        }

        val downloadedFlag = readDownloadedFlag(backupDirectory)
        if (!backupDirectory.renameTo(destinationDirectory)) {
            StorageOperations.copyDir(backupDirectory, destinationDirectory)
            StorageOperations.deleteDir(backupDirectory)
        }
        downloadedFlagFile(backupDirectory).delete()

        if (destinationName != originalName) {
            XstreamSerializer.renameProject(
                File(destinationDirectory, Constants.CODE_XML_FILE_NAME),
                destinationName
            )
        }
        return RestoredProject(destinationName, downloadedFlag)
    }

    private fun backupDirectories(): List<File> =
        undoDirectory.listFiles()
            ?.filter { File(it, Constants.CODE_XML_FILE_NAME).exists() }
            ?.sortedBy { it.name }
            .orEmpty()

    private fun projectDirectoryFor(projectName: String): File =
        File(rootDirectory, FileMetaDataExtractor.encodeSpecialCharsForFileSystem(projectName))

    private fun downloadedFlagFile(backupDirectory: File): File =
        File(undoDirectory, backupDirectory.name + DOWNLOADED_FLAG_SUFFIX)

    @Throws(IOException::class)
    private fun writeDownloadedFlag(backupDirectory: File, flag: Boolean?) {
        val flagFile = downloadedFlagFile(backupDirectory)
        if (flag == null) {
            flagFile.delete()
        } else {
            flagFile.writeText(flag.toString())
        }
    }

    private fun readDownloadedFlag(backupDirectory: File): Boolean? {
        val flagFile = downloadedFlagFile(backupDirectory)
        return if (flagFile.exists()) flagFile.readText().trim().toBoolean() else null
    }

    data class RestoredProject(val name: String, val downloadedProjectFlag: Boolean?)

    companion object {
        private val TAG = ProjectDeletionUndo::class.java.simpleName
        const val UNDO_DIRECTORY_NAME = ".projectDeletionUndo"
        private const val DOWNLOADED_FLAG_SUFFIX = ".downloaded"
    }
}
