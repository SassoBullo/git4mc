# Commands

The proposed command family is `/git4mc`.

| Command | Purpose |
| --- | --- |
| `/git4mc init <name>` | Create a repository and its build workspace. |
| `/git4mc commit <message>` | Snapshot and commit the active build. |
| `/git4mc status` | Show uncommitted workspace changes. |
| `/git4mc log` | Show commit history. |
| `/git4mc checkout <ref>` | Restore a commit or tag. |
| `/git4mc release <name>` | Create a local release from the current commit. |
| `/git4mc releases` | List local releases. |
| `/git4mc load-release <name>` | Load a release into the active workspace. |
| `/git4mc schematic [ref]` | Export a schematic for the current build or a release. |
| `/git4mc block <block>` | Place a block directly below the player. |
| `/git4mc gui` | Open the main chest GUI. |

Command names and arguments are provisional until the first implementation milestone is tested. Every command will have a chest-GUI equivalent where practical.
