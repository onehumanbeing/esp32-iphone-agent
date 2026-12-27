"""Ask an agent what to do on a phone screenshot; it answers by calling the Manina tools.

    MANINA_API_KEY=hsk_live_... OPENAI_API_KEY=sk-... python main.py screenshot.png "Open Settings"
"""

import sys
from pathlib import Path

from agents import Agent, Runner

from manina_tools import make_manina_tools


def main() -> None:
    path = Path(sys.argv[1] if len(sys.argv) > 1 else "screenshot.png")
    task = sys.argv[2] if len(sys.argv) > 2 else "Open Settings"

    agent = Agent(
        name="Phone helper",
        instructions=(
            "You help operate a phone from screenshots. Use the act tool for the next step of a task "
            "and the locate tool to find one control. Report the action and pixel coordinates you got back."
        ),
        tools=make_manina_tools(screenshot=path.read_bytes),
    )
    result = Runner.run_sync(agent, f"Task: {task}")
    print(result.final_output)


if __name__ == "__main__":
    main()
