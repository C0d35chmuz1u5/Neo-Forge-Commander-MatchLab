# Neo Forge Commander MatchLab

**Automated Magic: The Gathering Commander Deck Testing with Forge/NeoForge**

Commander MatchLab is a desktop application for automated Magic: The Gathering Commander deck testing using Forge/NeoForge.

It allows users to select Commander decks from their existing NeoForge installation, configure AI opponents, and run multiple AI-vs-AI simulations in parallel.

The application provides live progress monitoring, detailed game logs, deck exports, and consolidated match statistics to support systematic deck testing and analysis.

## Features

- **Automated Commander Testing** – Run batches of AI-vs-AI Commander matches without manual interaction.
- **Parallel Simulations** – Execute multiple independent matches simultaneously using separate Java processes.
- **Commander Deck Selection** – Load available Commander decks directly from NeoForge into searchable dropdown menus.
- **Configurable AI Players** – Set individual names for the test AI and opponent AI.
- **Configurable Simulations** – Configure match count, match timeout, and the number of simultaneous workers.
- **Live Progress Monitoring** – Track completed matches, queued matches, active workers, and overall progress through a progress bar.
- **Detailed Game Logs** – Save individual game logs for later gameplay analysis.
- **Deck Export** – Export both participating decks, including card quantities, editions, and collector numbers.
- **Match Statistics** – Generate a consolidated CSV summary containing match results, winners, turns, decisions, and execution times.
- **Process Management** – Cancel simulations from the GUI and terminate the batch process and its worker processes.
- **Dark Mode Interface** – Modern desktop interface with configuration panels, progress indicators, match overview, and event monitoring.

## Getting Started

### 1. Download and Extract

1. Download the complete Commander MatchLab package.
2. Extract the ZIP archive into any directory.
3. Run `Start_GUI.bat`.

### 2. Configure NeoForge

On the first launch, select your NeoForge installation directory.

The GUI checks for the following files and directories:

- `NeoForge.exe`
- `app`
- `res\languages`

### 3. Automatic Setup

After selecting a valid NeoForge directory, the GUI automatically:

1. Copies the included `CommanderBatch.java` into the NeoForge root directory.
2. Compiles `CommanderBatch.java` using the local NeoForge libraries.
3. Loads the available Commander decks from NeoForge.
4. Enables the simulation controls after successful initialization.

The simulation cannot be started until the setup and deck import have completed successfully.

## User Interface

The application provides a dark-themed, two-column layout.

### Configuration Panel

Users can configure:

- Own Commander deck (the deck being tested).
- Opponent Commander deck.
- Number of matches to simulate.
- Maximum match duration in seconds.
- Test AI player name.
- Opponent AI player name.
- Number of simultaneous worker processes.

### Simulation Monitoring

During execution, the interface displays:

- Overall progress percentage.
- Completed matches.
- Running worker processes.
- Queued matches.
- Successful, incomplete, and failed matches.
- Individual match results and execution times.

The results directory is displayed in the interface and can be opened directly.

### Cancellation

Simulations can be cancelled at any time.

When cancelled, the application terminates the batch process and its worker process tree, including active Java worker processes.

## Commander Deck Selection

Commander decks are loaded directly from NeoForge using:

`DeckProxy.getAllCommanderDecks()`

The deck selection system:

- Loads Commander decks from the NeoForge installation.
- Sorts deck names alphabetically.
- Removes duplicate deck names.
- Populates the own-deck and opponent-deck dropdowns.
- Restores the previously selected decks and configuration values.
- Supports reloading the Commander deck list through the GUI.

Deck discovery is performed in a separate Java process.

## Simulation Architecture

Commander MatchLab uses a separate Java process for each match.

The main application coordinates the workers and collects their results.

Each match runs independently, allowing multiple Commander simulations to execute concurrently.

The batch process communicates with the GUI through **JSON Lines (JSONL)** events written to standard output (`stdout`).

This allows the GUI to update progress and match status without parsing human-readable console output.

Diagnostic messages, export logs, and individual match logs are stored separately.

## Output Files

Each batch creates a timestamped directory inside `test-results`.

Example:

```text
test-results/
└── 20261221_014108/
    ├── batch.log
    ├── deck-export.log
    ├── deck-seat-0-*.txt
    ├── deck-seat-1-*.txt
    ├── match-001.log
    ├── match-001-gamelog.txt
    ├── match-001-result.properties
    ├── match-002.log
    ├── match-002-gamelog.txt
    ├── match-002-result.properties
    └── summary.csv
```

### Output Description

| File | Description |
|---|---|
| `batch.log` | Main batch diagnostics |
| `deck-export.log` | Deck export process output |
| `deck-seat-*.txt` | Exported deck lists and player information |
| `match-XXX.log` | Individual worker process logs |
| `match-XXX-gamelog.txt` | Detailed game events |
| `match-XXX-result.properties` | Structured result of an individual match |
| `summary.csv` | Consolidated results of the entire batch |

The CSV summary includes:

- Match number
- Match status
- Own deck and AI player
- Opponent deck and AI player
- Winner and match winner
- Number of turns
- Number of AI decisions
- Match execution

See [Drive]:\Users\[User]\AppData\Roaming\CommanderBatchGUI\settings.properties for saved configurations.
