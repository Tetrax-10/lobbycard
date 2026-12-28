"""Regional release dates and current offers for the wallpaper badge row."""
from datetime import date, timedelta


DEFAULT = dict(mode="AUTO", region="", dates=True, countdown=True, cinemas=True,
               streaming=True, purchases=False, names=True, limit=3)


def normalize(data, strict=False):
    out = DEFAULT.copy()
    if not isinstance(data, dict):
        if strict:
            raise ValueError("availability must be an object")
        return out
    for key, default in DEFAULT.items():
        value = data.get(key, default)
        valid = type(value) is type(default)
        if key == "region":
            valid = valid and (not value or (len(value) == 2 and value.isascii()
                                             and value.isalpha() and value.isupper()))
        elif key == "mode":
            valid = value in ("AUTO", "ALWAYS", "UPCOMING", "MISSING", "OFF")
        elif key == "limit":
            valid = valid and 1 <= value <= 5
        if valid:
            out[key] = value
        elif strict:
            raise ValueError(f"Invalid availability.{key}")
    return out


def _date(raw):
    try:
        return date.fromisoformat(str(raw)[:10])
    except ValueError:
        return None


def _display(day):
    return f"{day.day} {day:%b %Y}"


def badges(options, movie, details, rated, today, now_playing):
    """Return (icon, value, caption, TMDB logo path) tuples, or keep the rating row."""
    mode = options["mode"]
    if mode == "OFF" or (rated and mode == "MISSING"):
        return []
    country = options["region"] or "US"
    countries = (details.get("release_dates") or {}).get("results") or []
    local = next((area for area in countries if area.get("iso_3166_1") == country), {})
    dates = local.get("release_dates") or []

    def first(kind):
        days = (_date(row.get("release_date")) for row in dates if row.get("type") == kind)
        return min(filter(None, days), default=None)

    theater = (first(3) or first(2)) if movie else None
    digital = first(4) if movie else None
    premiere = _date(details.get("release_date"))
    launch = min(filter(None, (theater, digital)), default=premiere)
    upcoming = launch is not None and launch >= today
    if not upcoming and (mode == "UPCOMING" or (mode == "AUTO" and rated)):
        return []
    opening = theater or premiere
    showing = (movie and options["cinemas"] and opening and today - timedelta(days=90) <= opening <= today
               and now_playing())
    target = launch if upcoming else digital if digital and digital >= today else None
    event = "Release date"
    if not movie:
        event = "Series premiere"
    elif target and target == digital and target != theater:
        event = "Digital release"
    elif theater and options["cinemas"]:
        event = "In theaters"

    rows = []
    if showing:
        rows.append(("ticket", "Now showing", "In theaters", ""))
    elif upcoming and event == "In theaters" and target != today:
        rows.append(("ticket", "Coming soon", event, ""))
    if target:
        caption = "Release date" if event == "In theaters" and rows else event
        if options["dates"]:
            rows.append(("calendar", _display(target), caption, ""))
        if options["countdown"]:
            days = (target - today).days
            value = {0: "Today", 1: "Tomorrow"}.get(days, f"{days} days left")
            label = f"As of {_display(today)}" if options["dates"] else caption
            rows.append(("clock", value, label, ""))
    elif showing and options["dates"] and theater:
        rows.append(("calendar", _display(theater), "Theatrical release", ""))

    offers = ((details.get("watch/providers") or {}).get("results") or {}).get(country) or {}
    seen = set()
    if not upcoming or launch == today:
        for kind, label in (("flatrate", "Stream"), ("rent", "Rent"), ("buy", "Buy")):
            if not options["streaming" if kind == "flatrate" else "purchases"]:
                continue
            for offer in offers.get(kind) or []:
                key = offer.get("provider_id")
                name = (offer.get("provider_name") or "").strip()[:40]
                if not key or not name or key in seen or len(seen) >= options["limit"]:
                    continue
                caption = label if seen else f"{label} · JustWatch"
                seen.add(key)
                rows.append(("provider", name, caption, offer.get("logo_path") or ""))
    revenue = details.get("revenue") or 0
    if showing and not target and revenue > 0 and not seen:
        amount = (f"${revenue / 1e9:.2f}B" if revenue >= 1e9 else
                  f"${revenue / 1e6:.1f}M" if revenue >= 1e6 else f"${revenue:,}")
        rows.append(("revenue", amount, "Worldwide gross", ""))
    return rows
