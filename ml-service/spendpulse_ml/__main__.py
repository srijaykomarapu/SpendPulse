"""Run the private capture service on the loopback interface."""

import asyncio
import os
import sys

import uvicorn


def main() -> None:
    config = uvicorn.Config("spendpulse_ml.app:app", host="127.0.0.1",
                            port=int(os.getenv("ML_SERVICE_PORT", "8000")))
    server = uvicorn.Server(config)
    if sys.platform == "win32":
        # The Windows Proactor can lose its listening socket on transient connection resets.
        with asyncio.Runner(loop_factory=asyncio.SelectorEventLoop) as runner:
            runner.run(server.serve())
    else:
        server.run()


if __name__ == "__main__":
    main()
