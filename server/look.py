"""Custom wallpaper look settings shared by the renderer and API."""
import copy
import hashlib
import json
import os
from threading import Lock

import availability

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
LOOK_FILE = os.path.join(BASE_DIR, "data", "look.json")

RATING_LABELS = {
    "imdb": "IMDb",
    "letterboxd": "Letterboxd",
    "tmdb": "TMDB",
    "rt": "Rotten Tomatoes",
    "rt_critics": "RT Critics",
    "rt_audience": "RT Audience",
    "trakt": "Trakt",
    "metacritic": "Metacritic",
    "rogerebert": "Roger Ebert",
    "myanimelist": "MyAnimeList",
    "score": "MDBList",
}
RATING_KEYS = tuple(RATING_LABELS)
BACKUP_KEYS = tuple(key for key in RATING_KEYS if key not in ("rt_critics", "rt_audience"))

BACKDROP_SCALE_MIN, BACKDROP_SCALE_MAX = 0.66, 1.00
GRAIN_MIN, GRAIN_MAX = 0, 25
RATING_SIZE_MIN, RATING_SIZE_MAX = 70, 130
GRADIENT_MIN, GRADIENT_MAX = 0, 200
DEFAULT_BOX_STYLE = dict(finish="FROSTED", radius=25, strength=50, tint="BRIGHT")

DEFAULT_LOOK = {
    "backdropScale": 0.90,
    "grain": 14,
    "gradient": 100,
    "artworkOnly": False,
    "showInformation": True,
    "gradientEnabled": True,
    "ratingSize": 100,
    "ratingLabels": True,
    "ratingLabelSize": 100,
    "boxStyle": DEFAULT_BOX_STYLE.copy(),
    "availability": availability.DEFAULT.copy(),
    "ratings": {
        "movie": ["imdb", "letterboxd", "rt"],
        "tv": ["imdb", "tmdb", "rt", "trakt"],
        "fallback": False,
        "movieMinimum": 3,
        "tvMinimum": 3,
        "backups": ["letterboxd", "imdb", "tmdb", "rt", "trakt", "metacritic", "score", "rogerebert"],
    },
}

_lock = Lock()


def _number(value, key, low, high, integer=False, strict=False):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{key} must be a number")
    if value != value or value in (float("inf"), float("-inf")):
        raise ValueError(f"{key} must be a number")
    if strict and not low <= value <= high:
        raise ValueError(f"{key} must be between {low} and {high}")
    value = max(low, min(high, value))
    if integer:
        return int(round(value))
    return round(float(value), 2)


def _rating_list(value, key, default, strict=False):
    if not isinstance(value, list):
        if strict:
            raise ValueError(f"ratings.{key} must be a list")
        return list(default)
    if strict and any(not isinstance(item, str) or item not in RATING_KEYS for item in value):
        raise ValueError("Unknown rating")
    out = []
    for item in value:
        if isinstance(item, str) and item in RATING_KEYS and item not in out:
            out.append(item)
    return out


def normalize_box_style(data, strict=False):
    out = DEFAULT_BOX_STYLE.copy()
    if not isinstance(data, dict):
        if strict:
            raise ValueError("boxStyle must be an object")
        return out
    for key, choices in (("finish", ("FROSTED", "GLASS", "CLEAR", "LIQUID", "OUTLINE")),
                         ("tint", ("BRIGHT", "DARK"))):
        value = data.get(key, out[key])
        if value in choices:
            out[key] = value
        elif strict:
            raise ValueError(f"Invalid boxStyle.{key}")
    for key in ("radius", "strength"):
        value = data.get(key, out[key])
        if type(value) is int and (not strict or 0 <= value <= 100):
            out[key] = max(0, min(100, value))
        elif strict:
            raise ValueError(f"boxStyle.{key} must be an integer from 0 to 100")
    return out


def normalize_look(data=None, strict=False):
    """Return a complete look profile; strict mode rejects invalid API input."""
    if data is None:
        if strict:
            raise ValueError("Look must be an object")
        data = {}
    if not isinstance(data, dict):
        if strict:
            raise ValueError("Look must be an object")
        data = {}
    ratings = data.get("ratings")
    if ratings is None:
        ratings = {}
    if not isinstance(ratings, dict):
        if strict:
            raise ValueError("ratings must be an object")
        ratings = {}
    out = {}
    for key, low, high, integer in (
        ("backdropScale", BACKDROP_SCALE_MIN, BACKDROP_SCALE_MAX, False),
        ("grain", GRAIN_MIN, GRAIN_MAX, True),
        ("gradient", GRADIENT_MIN, GRADIENT_MAX, True),
        ("ratingSize", RATING_SIZE_MIN, RATING_SIZE_MAX, True),
        ("ratingLabelSize", RATING_SIZE_MIN, RATING_SIZE_MAX, True),
    ):
        default = DEFAULT_LOOK[key]
        if key in data:
            try:
                out[key] = _number(data[key], key, low, high, integer, strict)
            except ValueError:
                if strict:
                    raise
                out[key] = default
        else:
            out[key] = default
    for key in ("ratingLabels", "artworkOnly", "showInformation", "gradientEnabled"):
        value = data.get(key, DEFAULT_LOOK[key])
        if not isinstance(value, bool):
            if strict:
                raise ValueError(f"{key} must be a boolean")
            value = DEFAULT_LOOK[key]
        out[key] = value
    out["boxStyle"] = normalize_box_style(data.get("boxStyle", {}), strict)
    out["availability"] = availability.normalize(data.get("availability", {}), strict)
    fallback = ratings.get("fallback", False)
    if strict and not isinstance(fallback, bool):
        raise ValueError("ratings.fallback must be a boolean")
    defaults = DEFAULT_LOOK["ratings"]["backups"]
    backups = _rating_list(ratings.get("backups", defaults), "backups", defaults, strict)
    if strict and any(key not in BACKUP_KEYS for key in backups):
        raise ValueError("Use rt for the Rotten Tomatoes backup")
    out["ratings"] = {"fallback": fallback is True, "backups": [key for key in backups if key in BACKUP_KEYS]}
    for media in ("movie", "tv"):
        key = media + "Minimum"
        minimum = ratings.get(key, 3)
        if strict and (type(minimum) is not int or not 0 <= minimum <= 10):
            raise ValueError(f"ratings.{key} must be an integer from 0 to 10")
        out["ratings"][key] = min(10, max(0, minimum)) if type(minimum) is int else 3
        default = DEFAULT_LOOK["ratings"][media]
        if media in ratings:
            try:
                out["ratings"][media] = _rating_list(ratings[media], media, default, strict)
            except ValueError:
                if strict:
                    raise
                out["ratings"][media] = list(default)
        else:
            out["ratings"][media] = list(default)
        split_key = "splitMovieRt" if media == "movie" else "splitTvRt"
        split = ratings.get(split_key, False)
        if strict and not isinstance(split, bool):
            raise ValueError(f"ratings.{split_key} must be a boolean")
        order = out["ratings"][media]
        if split is True or "rt_critics" in order or "rt_audience" in order:
            out["ratings"][split_key] = True
            out["ratings"][media] = [key for key in order if key != "rt"]
    return out


def normalize_or_default(data):
    try:
        return normalize_look(data)
    except (ValueError, TypeError):
        return copy.deepcopy(DEFAULT_LOOK)


def load_look():
    try:
        with open(LOOK_FILE, "r", encoding="utf-8") as f:
            return normalize_or_default(json.load(f))
    except (OSError, ValueError, TypeError):
        return copy.deepcopy(DEFAULT_LOOK)


def save_look(data):
    normalized = normalize_look(data, strict=True)
    with _lock:
        os.makedirs(os.path.dirname(LOOK_FILE), exist_ok=True)
        tmp = LOOK_FILE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(normalized, f, indent=2)
        os.replace(tmp, LOOK_FILE)
    return normalized


def rating_order(look, is_movie):
    return normalized(look)["ratings"]["movie" if is_movie else "tv"]


def visible_ratings(settings, movie, values):
    media = "movie" if movie else "tv"
    visible = [key for key in settings[media] if values.get(key)]
    if not settings["fallback"]:
        return visible
    split = settings.get("splitMovieRt" if movie else "splitTvRt")
    for key in settings["backups"]:
        for choice in (("rt_critics", "rt_audience") if key == "rt" and split else (key,)):
            if len(visible) >= settings[media + "Minimum"]:
                return visible
            if choice not in visible and values.get(choice):
                visible.append(choice)
    return visible


def normalized(look):
    return normalize_look(look)


def draws_information(look):
    return not look["artworkOnly"] and look["showInformation"]


def look_hash(look):
    """Default look keeps the pre-1.2 cache key; changes invalidate renders."""
    normalized = normalize_look(look)
    if normalized == DEFAULT_LOOK:
        return ""
    for key in ("artworkOnly", "showInformation", "gradientEnabled"):
        if normalized[key] == DEFAULT_LOOK[key]:
            del normalized[key]  # Keep pre-artwork custom Look hashes unchanged.
    if normalized["boxStyle"] == DEFAULT_BOX_STYLE:
        del normalized["boxStyle"]  # Preserve existing custom-look cache keys.
    elif normalized["boxStyle"]["finish"] == "LIQUID":
        normalized["lens"] = 3  # Liquid glass material revision; only Liquid renders re-key.
    payload = json.dumps(normalized, sort_keys=True, separators=(",", ":"))
    return "look:" + hashlib.sha256(payload.encode("utf-8")).hexdigest()[:16]
