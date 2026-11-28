"""Command line entry point: python -m crumb eval [options]"""

import argparse
import os
import sys
from pathlib import Path

from .anthropic_client import AnthropicClient
from .evals import load_cases, run_eval
from .mock_client import MockClient

RESULTS_DIR = Path(__file__).resolve().parents[2] / "results"
DEFAULT_MODEL = "claude-haiku-5-5"


def main() -> int:
    parser = argparse.ArgumentParser(prog="python -m crumb")
    sub = parser.add_subparsers(dest="command", required=True)
    eval_parser = sub.add_parser("eval", help="Run the eval set")
    eval_parser.add_argument("--provider", choices=["anthropic", "mock"], default="anthropic")
    eval_parser.add_argument("--case", action="append", help="Only run this case id (repeatable)")
    eval_parser.add_argument("--concurrency", type=int, default=8)
    args = parser.parse_args()

    if args.provider == "anthropic":
        api_key = os.environ.get("ANTHROPIC_API_KEY")
        if not api_key:
            print("ANTHROPIC_API_KEY is not set", file=sys.stderr)
            return 2
        model = os.environ.get("CRUMB_MODEL", DEFAULT_MODEL)
        client = AnthropicClient(api_key=api_key, model=model)
    else:
        model = "vendor-b-mock"
        client = MockClient()

    cases = load_cases()
    if args.case:
        unknown = set(args.case) - {c["id"] for c in cases}
        if unknown:
            print(f"Unknown case id(s): {', '.join(sorted(unknown))}", file=sys.stderr)
            return 2
        cases = [c for c in cases if c["id"] in set(args.case)]

    summary = run_eval(client, cases, RESULTS_DIR, args.concurrency, {"provider": args.provider, "model": model})

    for r in summary.case_results:
        print(f"{'PASS' if r['passed'] else 'FAIL'}  {r['id']:<14} {r['description']}")
        for failure in r["failures"]:
            print(f"        - {failure.strip().splitlines()[-1] if failure.startswith('call error') else failure}")
    print()
    for category, (passed, total) in sorted(summary.by_category.items()):
        print(f"{category:<14} {passed}/{total}")
    print(f"\nTOTAL {summary.passed}/{summary.total}  ({100 * summary.passed / max(summary.total, 1):.0f}%)")
    print(f"Full transcripts: {summary.results_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
