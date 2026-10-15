"""Show estimated spending from data/usage.json.

    python -m tools.usage            # the last 7 days and this month
    python -m tools.usage --days 30
"""

from __future__ import annotations

import argparse
import sys
from datetime import date, timedelta

from core.config import load_config
from core.registry import ConfigError
from server.budget import CATEGORIES
from server.settings import ServerSettings, build_budget


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--days", type=int, default=7)
    args = parser.parse_args()
    try:
        budget = build_budget(ServerSettings.from_config(load_config()))
    except ConfigError as exc:
        print(exc)
        return 1
    if budget is None:
        print("Spending caps are off ([budget] enabled = false).")
        return 0

    today = date.fromisoformat(budget.today())
    print(f"{'date':<12}" + "".join(f"{k:>9}" for k in CATEGORIES) + f"{'total':>9}")
    for offset in range(args.days - 1, -1, -1):
        day = (today - timedelta(days=offset)).isoformat()
        costs = budget.day(day)
        print(f"{day:<12}" + "".join(f"{costs[k]:>9.3f}" for k in CATEGORIES) + f"{sum(costs.values()):>9.3f}")
    print()
    print(budget.summary())
    print("Estimates from the prices in secure.config; your providers' dashboards are authoritative.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
