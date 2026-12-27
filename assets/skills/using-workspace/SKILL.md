---
name: using-workspace
description: How to use your tools for the files in your workspace.
---
# Workspace files

These notes cover only the tools you have. Whether a call waits for the owner's confirmation is set by this profile's grants.

- Your workspace is private to this profile and shared by its sessions. Paths outside it are refused.
- `ls`: list a folder to see what is there before you assume a file exists.
- `find`: locate files by name pattern when you do not know the folder.
- `grep`: search file contents; narrow it to a folder or file type when the result would be long.
- `read`: read a file. For a long file, read it a part at a time.
- `read`: read a file before you change it, so you do not rely on memory of its contents.
- `edit`: change part of a file by replacing exact text. The old text must match exactly and only once.
- `write`: create a file or replace all of its contents. Do not use it to change a few lines of a long file you have not seen in full.
- Files the owner attaches or shares arrive in `inbox/`.
- `write`: a file you put in `outbox/` is copied to the owner's Documents/AgentLab folder for this profile, if the app has All files access.
