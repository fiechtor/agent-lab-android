# PROTOTYPE: profile editor and confirmation prompt (issue #16). Throwaway, not part of Agent Lab.

Question: how should the profile editor and the confirmation prompt look and behave?

A separate app (`nl.fiechtor.profileproto`). One fake profile in memory; nothing is stored or run.
The tool list is illustrative: which phone tools ship is #18.
Three variants, switched with the arrows in the bottom bar:

- A "One long page": areas with Read and Write switches that expand in place; confirmation as a dialog.
- B "Drill down": overview, then tools, area and rules screens; confirmation as a bottom sheet.
- C "By trust level": tools listed under Never asks / Asks you first; confirmation as a card in the chat.

The bar also fires an SMS confirmation, a command guard hit and a Builder agent proposal, and shows a log.

    ./run.sh        # build in Docker, install, launch

## Verdict

Editor: A. Confirmation: B. Builder agent proposal: B. The decisions are in the closing comment of issue #16.
This code is not the design: the data is fake and one tool's wording is hard-coded.
