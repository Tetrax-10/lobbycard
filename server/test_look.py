"""Look profile tests. Run from server/ with python -m unittest."""
import unittest
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import Mock, patch

import access
import app
import gallery
import look
import wallpaper_engine as engine


class LookTests(unittest.TestCase):
    def test_artwork_rendering_and_independent_switches(self):
        source = engine.Image.new("RGB", (320, 180), (180, 180, 180))
        data = BytesIO()
        source.save(data, "PNG")
        with TemporaryDirectory() as tmp, \
             patch.multiple(engine, DATA_DIR=tmp, DIR_COLOR=tmp + "/color", DIR_DARK=tmp + "/dark",
                            VARIANT_COLOR=True, VARIANT_DARK=True), \
             patch.object(engine.requests, "get") as get, \
             patch.object(engine, "get_logo", return_value=None) as logo:
            get.return_value.status_code = 200
            get.return_value.content = data.getvalue()

            def render(**settings):
                return engine.process_item(
                    "offline", "Sample", True, "Drama", "2026", 8, 42, "", "Overview",
                    "95 min", None, "G", "", {}, "", look=settings)

            for settings in (dict(artworkOnly=True), dict(gradientEnabled=False, showInformation=False)):
                files = render(**settings)
                self.assertEqual(set(files), {"color", "dark"})
                for path in files.values():
                    with engine.Image.open(path) as image:
                        self.assertEqual(image.size, (3840, 2160))
                        self.assertEqual(image.getextrema(), ((180, 180),) * 3)
            with engine.Image.open(render(showInformation=False, gradient=0)["dark"]) as image:
                self.assertEqual(image.getpixel((0, 2159)), (0, 0, 0))
                self.assertAlmostEqual(image.getpixel((2400, 600))[0], 117, delta=2)
            logo.assert_not_called()
            logo.return_value = "/logo.png"
            wordmark = engine.Image.new("RGBA", (200, 80))
            wordmark.paste("white", (10, 10, 190, 70))
            png = BytesIO()
            wordmark.save(png, "PNG")
            logo_response = Mock(status_code=200, content=png.getvalue(), headers={"Content-Type": "image/png"})
            get.side_effect = [get.return_value, logo_response, logo_response]
            with engine.Image.open(render(gradientEnabled=False)["dark"]) as image:
                self.assertEqual(image.getpixel((0, 2159)), (180, 180, 180))
                self.assertGreater(image.getextrema()[0][1], 200)
            logo.assert_called_once()

    def test_box_style_normalization_and_cache(self):
        original = {"ratingSize": 120}
        self.assertEqual(look.look_hash(original), look.look_hash(dict(original, boxStyle=look.DEFAULT_BOX_STYLE)))
        self.assertEqual(look.normalize_box_style({"radius": -1, "strength": 110}),
                         dict(look.DEFAULT_BOX_STYLE, radius=0, strength=100))
        for finish in ("FROSTED", "CLEAR", "GLASS", "LIQUID", "OUTLINE"):
            style = dict(finish=finish, radius=60, strength=72, tint="DARK")
            custom = dict(original, boxStyle=style)
            self.assertEqual(look.normalize_look(custom, strict=True)["boxStyle"], style)
            self.assertNotEqual(look.look_hash(original), look.look_hash(custom))
        for bad in (None, {"radius": 101}, {"strength": False}, {"tint": "?"}, {"finish": "?"}):
            with self.assertRaises(ValueError):
                look.normalize_look({"boxStyle": bad}, strict=True)
        # The Liquid material revision re-keys Liquid looks only; other styles keep their cache keys.
        import hashlib, json
        def old_hash(custom):
            normalized = look.normalize_look(custom)
            for key in ("artworkOnly", "showInformation", "gradientEnabled"):
                del normalized[key]
            if normalized["boxStyle"] == look.DEFAULT_BOX_STYLE:
                del normalized["boxStyle"]
            payload = json.dumps(normalized, sort_keys=True, separators=(",", ":"))
            return "look:" + hashlib.sha256(payload.encode("utf-8")).hexdigest()[:16]
        glass = dict(original, boxStyle=dict(finish="GLASS", radius=60, strength=72, tint="DARK"))
        liquid = dict(original, boxStyle=dict(finish="LIQUID", radius=60, strength=72, tint="DARK"))
        self.assertEqual(look.look_hash(glass), old_hash(glass))
        self.assertNotEqual(look.look_hash(liquid), old_hash(liquid))
        self.assertNotEqual(look.look_hash(liquid), look.look_hash(glass))

    def test_only_black_wordmarks_are_whitened(self):
        image = engine.Image.new("RGBA", (10, 10), "#090909")
        self.assertTrue(engine.black_wordmark(image))
        image.putpixel((0, 0), (255, 0, 32, 255))
        image.putpixel((1, 0), (0, 0, 221, 255))
        self.assertFalse(engine.black_wordmark(image))
        self.assertFalse(engine.black_wordmark(engine.Image.new("RGBA", (1, 1), "#400000")))
        self.assertFalse(engine.black_wordmark(engine.Image.new("RGBA", (1, 1))))

    def test_regional_availability_and_rollover(self):
        from datetime import date, timedelta
        import availability
        today = date(2026, 12, 27)
        details = {"release_date": "2026-09-01", "release_dates": {"results": [
            {"iso_3166_1": "FR", "release_dates": [{"type": 3, "release_date": "2027-01-23T00:00:00Z"}]},
            {"iso_3166_1": "US", "release_dates": [{"type": 3, "release_date": "2026-12-15"},
                                                  {"type": 4, "release_date": "2027-01-23"}]}]}}

        def rows(day=0, rated=True, **options):
            return availability.badges(availability.normalize(options), True, details, rated,
                                       today + timedelta(days=day), lambda: True)

        self.assertFalse(rows())
        self.assertEqual([r[1] for r in rows(region="FR")], ["Coming soon", "23 Jan 2027", "27 days left"])
        self.assertEqual([r[2] for r in rows(region="FR")], ["In theaters", "Release date", "As of 27 Dec 2026"])
        self.assertEqual(rows(26, region="FR")[-1][1], "Tomorrow")
        self.assertEqual(rows(27, region="FR")[-1][1], "Today")
        self.assertFalse(rows(28, region="FR"))
        self.assertEqual(rows(rated=False)[1][2], "Digital release")
        self.assertEqual(rows(mode="ALWAYS")[0][1], "Now showing")
        self.assertFalse(rows(mode="OFF", rated=False))
        details["release_dates"]["results"][1]["release_dates"] = [
            {"type": 3, "release_date": "2024-09-27"}, {"type": 2, "release_date": "2027-01-01"}]
        self.assertEqual(rows(mode="ALWAYS")[0][2], "Back in theaters")
        self.assertEqual(rows(mode="ALWAYS")[1][1], "5 days left")
        self.assertFalse(rows())
        for bad in (None, {"region": "zzz"}, {"dates": 1}, {"limit": 6}, {"mode": "?"}):
            with self.assertRaises(ValueError):
                look.normalize_look({"availability": bad}, strict=True)

    def test_streaming_alongside_ratings(self):
        from datetime import date
        import availability
        details = {"watch/providers": {"results": {"US": {
            "flatrate": [{"provider_id": 1, "logo_path": "/a.png"}, {"provider_id": 2}],
            "free": [{"provider_id": 3, "logo_path": "/b.jpg"}],
            "ads": [{"provider_id": 4, "logo_path": "/b.jpg"}],
            "rent": [{"provider_id": 1, "logo_path": "/dup.jpg"}, {"provider_id": 5, "logo_path": "/c.jpg"}]
        }}}}
        def logos(**options):
            rows = availability.badges(availability.normalize(options), True, details, True, date.today(),
                                       lambda: self.fail("Unexpected cinema check"))
            return [row[3] for row in rows]
        self.assertEqual(logos(), ["/a.png", "/b.jpg"])
        self.assertEqual(logos(purchases=True), ["/a.png", "/b.jpg", "/c.jpg"])
        self.assertEqual(logos(limit=1), ["/a.png"])
        for config in ({"mode": "MISSING"}, {"mode": "UPCOMING"}, {"streaming": False}, {"region": "FR"}):
            self.assertEqual(logos(**config), [])
        for key in ("servicesFirst", "divider"):
            with self.assertRaises(ValueError):
                availability.normalize({key: 1}, strict=True)

    def test_service_family_priority_before_limit(self):
        import availability
        offers = [(1796, "Netflix Standard with Ads"), (175, "Netflix Kids"),
                  (197, "BritBox Amazon Channel"), (9, "Amazon Prime Video"),
                  (8, "Netflix"), (151, "BritBox"), (1825, "HBO Max Amazon Channel")]
        rows = [{"provider_id": key, "provider_name": name, "logo_path": f"/{key}.png"} for key, name in offers]
        data = {"watch/providers": {"results": {"US": {"flatrate": rows}}}}
        def logos(limit):
            return [row[3] for row in availability._services(availability.normalize({"limit": limit}), data, "US")]
        self.assertEqual(logos(3), ["/8.png", "/151.png", "/9.png"])
        self.assertEqual(logos(5), logos(3) + ["/1825.png"])

    def test_single_service_box_and_divider(self):
        logos = [("provider", "", "", engine.Image.new("RGBA", (92, 92), color))
                 for color in ("red", "blue", "green")]
        def render(rows, first, divider=True, order=("imdb",)):
            image = engine.Image.new("RGB", (3840, 480))
            with patch.object(engine, "_badge_box", wraps=engine._badge_box) as boxes:
                end, height = engine.draw_ratings(image, 230, 100, {"imdb": "8.0"}, None, order,
                                                  release_rows=rows, services_first=first, divider=divider)
            return image, end, [call.args[1] for call in boxes.call_args_list]
        image, end, boxes = render(logos, True)
        self.assertEqual(len(boxes), 2)
        self.assertEqual(boxes[1], 230 + 406 + 80)
        self.assertEqual(image.getpixel((309, 178)), (255, 0, 0))
        self.assertEqual(image.getpixel((257, 127)), (38, 38, 38))
        self.assertEqual(image.getpixel((676, 178)), (85, 85, 85))
        last, other_end, boxes = render(logos, False)
        self.assertEqual(end, other_end)
        self.assertEqual(last.getpixel((boxes[1] + 203, 178)), (0, 0, 255))
        self.assertEqual(render(logos, True, False)[1], end - 48)
        self.assertEqual(render(logos, True, order=())[1:], (636, [230]))
        self.assertEqual(render([("provider", "", "", None)], True)[1:], render([], True)[1:])
        self.assertEqual(render([], True, order=())[1:], (230, []))

    def test_mdblist_values_and_legacy_cache_refresh(self):
        data = {"score": 91, "score_average": 93, "ratings": [
            {"source": "rogerebert", "value": 4.0, "votes": None},
            {"source": "metacritic", "value": 96, "votes": 41},
            {"source": "metacriticuser", "value": 9, "votes": 71},
            {"source": "myanimelist", "value": 8.7, "votes": 400},
            {"source": "tomatoes", "value": 77, "votes": 100, "fresh": 1},
            {"source": "popcorn", "value": 98, "votes": 100},
        ]}
        expected = {"score": "9.1", "rogerebert": "4.0",
                    "metacritic": "96", "myanimelist": "8.7", "rt_audience": "98%",
                    "rt_critics": "77%", "rt_certified": True}
        with patch.object(engine, "MDBLIST_API_KEY", "test"), \
             patch.object(engine, "verified_hot_movies", return_value={1}) as verified, \
             patch.object(engine.requests, "get") as fetch:
            fetch.return_value.status_code = 200
            fetch.return_value.json.return_value = data
            memory = {"tt1": {"ratings": {"imdb": "8"}}}
            lookup = engine.batch_ratings(memory)
            self.assertEqual(lookup("tt1", 1, True), {**expected, "rt_verified": True})
            memory["tt2"] = {"ratings": expected, "ratings_version": engine.RATINGS_VERSION}
            self.assertEqual(lookup("tt2", 2, True), expected)
            self.assertEqual(lookup("tt2", 1, False), expected)
            self.assertEqual(fetch.call_count, 1)
            verified.assert_called_once()

    def test_zero_percent_with_votes_is_still_a_rating(self):
        ratings = engine.parse_mdblist_ratings({"ratings": [
            {"source": "tomatoes", "votes": 10, "value": 0},
            {"source": "popcorn", "votes": 0, "value": 0}]})
        self.assertEqual(ratings, {"rt_critics": "0%"})
        self.assertEqual(engine._rating_values(ratings, None)["rt"], "0%")
        self.assertEqual(engine.rt_logo("0%", None), "rt-rotten")

    def test_rating_strip_order_skips_missing_scores_and_fits_all_providers(self):
        ratings = {"rt_audience": "93%", "imdb": "8.5", "myanimelist": "8.7"}
        canvas = engine.Image.new("RGB", (3840, 480))
        with patch.object(engine, "draw_rating_badge", return_value=1) as draw:
            engine.draw_ratings(canvas, 0, 0, ratings, None, ["rt_critics", "myanimelist", "rt_audience"])
            self.assertEqual([call.args[3] for call in draw.call_args_list], ["myanimelist", "rt_audience"])
            engine.draw_ratings(canvas, 0, 0, ratings, None, ["rt"])
            self.assertEqual(draw.call_args.args[4:7], ("93%", "RT Audience", "rt-hot"))
            engine.draw_ratings(canvas, 0, 0, {"rt_critics": "77%", "rt_certified": True}, None, ["rt"])
            self.assertEqual(draw.call_args.args[4:7], ("77%", "RT Critics", "rt-certified"))
        order = [key for key in look.RATING_KEYS if key != "rt"]
        scores = dict.fromkeys(order, "10.0")
        scores.update(rt_critics="100%", rt_audience="100%")
        end, height = engine.draw_ratings(canvas, 230, 100, scores, 10, order, 130)
        self.assertLessEqual(end, 3610 + len(order))
        self.assertLessEqual(height, 204)
        self.assertGreater(end, 2400)

    def test_rating_backups_only_fill_missing_slots(self):
        settings = look.normalize_look({"ratings": {"movie": ["rt", "imdb"], "tv": ["imdb"],
            "tvMinimum": 2, "splitTvRt": True, "backups": ["imdb", "rt", "trakt", "tmdb"]}})["ratings"]
        values = engine._rating_values({"imdb": "8.1", "rt_critics": "77%", "trakt": "83"}, 7.9)
        self.assertEqual(look.visible_ratings(settings, True, values), ["rt", "imdb"])
        settings["fallback"] = True
        self.assertEqual(look.visible_ratings(settings, True, values), ["rt", "imdb", "trakt"])
        self.assertEqual(look.visible_ratings(settings, False, values), ["imdb", "rt_critics"])
        self.assertEqual(look.visible_ratings(settings, True, {"imdb": "8.1", "trakt": "83", "tmdb": "7.9"}),
                         ["imdb", "trakt", "tmdb"])
        self.assertEqual(look.visible_ratings(settings, True, {}), [])
        for invalid in ({"movieMinimum": -1}, {"tvMinimum": 11}, {"fallback": 1}, {"backups": ["rt_critics"]}):
            with self.assertRaises(ValueError):
                look.normalize_look({"ratings": invalid}, strict=True)

    def test_provider_name_size_only_affects_visible_names(self):
        self.assertEqual(look.RATING_LABELS["score"], "MDBList")
        self.assertTrue(look.normalize_look({"ratingSize": 120})["ratingLabels"])
        self.assertEqual(look.normalize_look({"ratingLabelSize": 45})["ratingLabelSize"], 70)

        def render(visible, size):
            image = engine.Image.new("RGB", (3840, 480))
            end, height = engine.draw_ratings(image, 230, 100, {"letterboxd": "4.2"}, None,
                                              ["letterboxd"], 100, visible, size)
            self.assertEqual(height, 157)
            return end, image

        small, _ = render(True, 70)
        large, _ = render(True, 130)
        hidden, image = render(False, 70)
        self.assertLess(hidden, small)
        self.assertLess(small, large)
        self.assertEqual(image, render(False, 130)[1])

    def test_box_finishes_and_corners(self):
        image = engine.Image.new("RGB", (800, 550), (80, 80, 80))
        def box(finish, **options):
            style = dict(look.DEFAULT_BOX_STYLE, finish=finish, **options)
            return engine._badge_box(image, 220, 190, 300, 1, style)
        centers = []
        for finish in ("FROSTED", "GLASS", "CLEAR", "LIQUID", "OUTLINE"):
            layer, mask = box(finish, radius=100)
            self.assertEqual(mask.getpixel((10, 10)), 0)
            self.assertEqual(mask.getpixel((150, 0)), 255)
            dark, square = box(finish, radius=0, tint="DARK")
            self.assertEqual(square.getpixel((0, 0)), 255)
            self.assertEqual(box(finish, strength=0)[0], image.crop((220, 190, 520, 347)))
            centers.append(layer.getpixel((150, 100))[0])
            if finish == "OUTLINE":
                self.assertEqual(centers[-1], 80)
                self.assertLess(dark.getpixel((150, 1))[0], 80)
                self.assertGreater(layer.getpixel((150, 1))[0], 80)
            else:
                self.assertLess(dark.getpixel((150, 100))[0], 80)
        self.assertEqual(len(set(centers)), 5)
        engine.ImageDraw.Draw(image).rectangle((220, 203, 519, 220), fill="red")
        liquid, _ = box("LIQUID", strength=100)
        self.assertGreater(liquid.getpixel((150, 4))[0], liquid.getpixel((150, 4))[1])
        self.assertEqual(*box("CLEAR")[0].getpixel((150, 4))[:2])

    def test_liquid_glass_adapts_and_lights_from_one_side(self):
        def luma(pixel):
            return (.2126 * pixel[0] + .7152 * pixel[1] + .0722 * pixel[2]) / 255
        mid = engine.Image.new("RGB", (300, 157), (128, 128, 128))
        bright, _ = engine._badge_box(mid, 0, 0, 300, 1, dict(look.DEFAULT_BOX_STYLE, finish="LIQUID", radius=100))
        dark, _ = engine._badge_box(mid, 0, 0, 300, 1, dict(look.DEFAULT_BOX_STYLE, finish="LIQUID",
                                                               radius=100, tint="DARK"))
        self.assertGreater(luma(bright.getpixel((150, 110))), luma((128, 128, 128)))
        self.assertLess(luma(dark.getpixel((150, 110))), luma((128, 128, 128)))
        # Upper-left rim receives the key light; the lower right is dimmer.
        self.assertGreater(luma(bright.getpixel((150, 2))), luma(bright.getpixel((150, 154))))
        # Bright artwork gets less milky body tint than dark artwork.
        lifted = []
        for value in (208, 32):
            backdrop = engine.Image.new("RGB", (300, 157), (value, value, value))
            lens, _ = engine._badge_box(backdrop, 0, 0, 300, 1,
                                        dict(look.DEFAULT_BOX_STYLE, finish="LIQUID", radius=100, strength=100))
            lifted.append(luma(lens.getpixel((150, 110))) - value / 255)
        self.assertGreater(lifted[0], 0)
        self.assertGreater(lifted[1], lifted[0])
        # One ambient value gives every badge in a row the same tint regardless of local artwork.
        style = dict(look.DEFAULT_BOX_STYLE, finish="LIQUID", radius=100, strength=100)
        alphas = []
        for value in (208, 32):
            backdrop = engine.Image.new("RGB", (300, 157), (value, value, value))
            lens, _ = engine._badge_box(backdrop, 0, 0, 300, 1, style, ambient=0.6)
            base = luma((value, value, value))
            alphas.append((luma(lens.getpixel((150, 110))) - base) / (1 - base))
        self.assertAlmostEqual(alphas[0], alphas[1], delta=0.01)

    def test_logo_bands_and_frosted_box_size(self):
        self.assertEqual(engine.rt_logo("59%", None), "rt-rotten")
        self.assertEqual(engine.rt_logo(None, "60%"), "rt-hot")
        self.assertEqual(engine.rt_logo("89%", "98%"), "rt1")
        self.assertEqual(engine.rt_logo("77%", "59%", certified=True), "rt-certified-stale")
        self.assertEqual(engine.rt_logo("77%", "88%", True, True), "rt-certified-verified")
        for a in (None, 59, 60, 90):
            for b in (None, 59, 60, 90):
                if a or b:
                    self.assertIsNotNone(engine._load_icon(engine.rt_logo(a, b, a == 90, b == 90)))
        for size, h in ((70, 110), (100, 157), (130, 204)):
            canvas = engine.Image.new("RGB", (3840, 480))
            _, height = engine.draw_ratings(canvas, 230, 100, {"imdb": "8.3"}, None, ["imdb"], size)
            self.assertEqual(height, h)
            self.assertEqual(canvas.getbbox()[3], 100 + h)

    def test_extended_providers_and_split_preferences_are_independent(self):
        movie = ["myanimelist", "rt_audience", "metacritic", "rogerebert", "score", "rt_critics"]
        profile = look.normalize_look({"ratings": {"movie": movie + ["rt"]}}, strict=True)
        self.assertEqual(look.rating_order(profile, True), movie)
        self.assertTrue(profile["ratings"]["splitMovieRt"])
        self.assertEqual(look.rating_order(profile, False), look.DEFAULT_LOOK["ratings"]["tv"])
        profile["ratings"]["movie"] = []
        self.assertEqual(look.normalize_look(profile, strict=True), profile)
        with self.assertRaises(ValueError):
            look.normalize_look({"ratings": {"splitTvRt": "yes"}}, strict=True)

    def test_defaults_preserve_existing_appearance(self):
        self.assertEqual(look.normalize_look(), look.DEFAULT_LOOK)
        self.assertEqual(look.look_hash(look.DEFAULT_LOOK), "")
        custom = look.normalize_look({"backdropScale": 0.75, "grain": 24, "gradient": 140})
        self.assertNotEqual(custom, look.DEFAULT_LOOK)
        self.assertNotEqual(look.look_hash(custom), "")

    def test_artwork_switches_preserve_zero_gradient_and_change_cache_keys(self):
        original = {"gradient": 0}
        self.assertTrue(look.normalize_look(original)["gradientEnabled"])
        hashes = {look.look_hash(original)}
        for key in ("artworkOnly", "showInformation", "gradientEnabled"):
            custom = {**original, key: not look.DEFAULT_LOOK[key]}
            self.assertEqual(look.normalize_look(custom, strict=True)[key], custom[key])
            hashes.add(look.look_hash(custom))
            with self.assertRaises(ValueError):
                look.normalize_look({key: 1}, strict=True)
        self.assertEqual(len(hashes), 4)

    def test_normalize_clamps_and_strict_validation_rejects_bad_input(self):
        loose = look.normalize_look({
            "backdropScale": 0.1, "grain": -5, "gradient": 999,
            "ratings": {"movie": ["letterboxd", "imdb", "letterboxd", "bogus"], "tv": []},
        })
        self.assertEqual(loose["backdropScale"], 0.66)
        self.assertEqual(look.normalize_look({"grain": 40})["grain"], 25)
        self.assertEqual(look.normalize_look({"ratingSize": 50})["ratingSize"], 70)
        self.assertEqual(loose["grain"], 0)
        self.assertEqual(loose["gradient"], 200)
        self.assertEqual(loose["ratings"]["movie"], ["letterboxd", "imdb"])
        self.assertEqual(loose["ratings"]["tv"], [])
        for bad in (
            None, [], {"backdropScale": "big"}, {"grain": True},
            {"gradient": 400}, {"ratings": {"movie": ["unknown"]}},
            {"grain": 26}, {"backdropScale": 0.65}, {"ratingSize": 131},
            {"ratingLabels": "off"}, {"ratingLabelSize": 69}, {"ratingLabelSize": 131},
            {"ratings": {"tv": "imdb"}},
        ):
            with self.assertRaises(ValueError):
                look.normalize_look(bad, strict=True)

    def test_save_and_load_round_trip_and_corrupt_fallback(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / "look.json"
            with patch.object(look, "LOOK_FILE", str(path)):
                saved = look.save_look({
                    "backdropScale": 0.75, "grain": 22, "gradient": 130,
                    "ratings": {"movie": ["letterboxd", "imdb"], "tv": ["trakt", "tmdb"]},
                })
                self.assertEqual(look.load_look(), saved)
                path.write_text("{broken", encoding="utf-8")
                self.assertEqual(look.load_look(), look.DEFAULT_LOOK)

    def test_api_get_put_and_render_validation(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / "look.json"
            with patch.object(look, "LOOK_FILE", str(path)), \
                 patch.object(access, "enabled", False):
                client = app.app.test_client()
                self.assertTrue(client.get("/api/status").get_json()["supportsLook"])
                self.assertTrue(client.get("/api/status").get_json()["supportsBoxStyle"])
                self.assertTrue(client.get("/api/status").get_json()["supportsArtworkControls"])
                self.assertEqual(client.get("/api/look").get_json(), look.DEFAULT_LOOK)
                update = {
                    "backdropScale": 0.7, "grain": 20, "gradient": 150,
                    "artworkOnly": True, "showInformation": False, "gradientEnabled": False,
                    "ratingLabels": False, "ratingLabelSize": 115,
                    "boxStyle": {"finish": "LIQUID", "strength": 70, "radius": 40, "tint": "DARK"},
                    "ratings": {"movie": ["letterboxd", "imdb"], "tv": ["trakt", "imdb"]},
                }
                response = client.put("/api/look", json=update)
                self.assertEqual(response.status_code, 200)
                self.assertEqual(response.get_json(), look.normalize_look(update, strict=True))
                self.assertEqual(client.get("/api/look").get_json(), response.get_json())
                self.assertEqual(client.put("/api/look", json={"grain": 100}).status_code, 400)
                self.assertEqual(client.put("/api/look", json=None).status_code, 400)

                body = {"titles": ["movie/1"], "theme": "COLOR", "look": update}
                with patch.object(gallery, "start_generation", return_value="job") as start:
                    self.assertEqual(client.post("/api/render", json=body).status_code, 202)
                    start.assert_called_once_with(
                        False, titles=[(1, True)], theme="COLOR", label="TV selection",
                        look=look.normalize_look(update, strict=True))
                bad = {**body, "look": {"ratings": {"tv": ["nope"]}}}
                self.assertEqual(client.post("/api/render", json=bad).status_code, 400)

    def test_completed_tv_job_and_replay_keep_the_selected_look(self):
        settings = look.normalize_look({"ratings": {"movie": ["letterboxd", "imdb"]}})
        with TemporaryDirectory() as tmp, \
             patch.object(gallery, "JOB_FILE", str(Path(tmp) / "job.json")), \
             patch.object(gallery, "LAST_RUN_FILE", str(Path(tmp) / "last.json")), \
             patch.object(gallery.threading, "Thread") as thread, \
             patch.object(access, "enabled", False):
            client = app.app.test_client()
            def render(**kwargs):
                self.assertEqual(kwargs["look"], settings)
                kwargs["published"](dict(tmdb_id=1, is_movie=True))

            with patch.object(gallery, "run_generation", side_effect=render):
                for endpoint, body in [("/api/render", {"titles": ["movie/1"], "look": settings}),
                                       ("/api/generate", {})]:
                    self.assertEqual(client.post(endpoint, json=body).status_code, 202)
                    gallery._run_generation(*thread.call_args.kwargs["args"])
                    job = gallery.last_job()
                    self.assertEqual(job["state"], "complete")
                    self.assertEqual(job["look"], settings)

    def test_generation_uses_look_and_invalidates_only_on_change(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            themes = {name: str(root / name) for name in ("COLOR", "DARK")}
            for directory in themes.values():
                Path(directory).mkdir()
            with patch.object(engine, "DIR_COLOR", themes["COLOR"]), \
                 patch.object(engine, "DIR_DARK", themes["DARK"]), \
                 patch.object(engine, "MEMORY_FILE", str(root / "memory.json")), \
                 patch.object(engine, "DATA_DIR", str(root)):
                details = dict(title="New", backdrop_path="/test", release_date="", runtime=90,
                               genre="", year="2026", tmdb_rating=7, tagline="", overview="")
                memory = {}

                def render(**kwargs):
                    key = kwargs.get("look")
                    self.assertIsNotNone(key)
                    Path(engine.DIR_COLOR, "3.jpg").write_bytes(b"jpeg")
                    return {"color": "3.jpg"}

                custom = look.normalize_look({"backdropScale": 0.75})
                with patch.object(engine, "load_memory", return_value=memory), \
                     patch.object(engine, "save_memory", return_value=None), \
                     patch.object(engine, "get_tmdb_details", return_value=details), \
                     patch.object(engine, "get_imdb_id", return_value="3"), \
                     patch.object(engine, "get_movie_certification", return_value="PG"), \
                     patch.object(engine, "get_mdblist_ratings", return_value={}), \
                     patch.object(engine, "process_item", side_effect=render) as process:
                    engine.run_generation(titles=[(3, True)], theme="COLOR", look=custom)
                    self.assertEqual(process.call_count, 1)
                    self.assertEqual(process.call_args.kwargs["look"], custom)
                    self.assertTrue(memory["3"]["theme_hashes"]["color"].endswith(
                        "|" + look.look_hash(custom)))
                    engine.run_generation(titles=[(3, True)], theme="COLOR", look=custom)
                    self.assertEqual(process.call_count, 1)
                    changed = look.normalize_look({"backdropScale": 0.75, "grain": 20})
                    engine.run_generation(titles=[(3, True)], theme="COLOR", look=changed)
                    self.assertEqual(process.call_count, 2)
                    from datetime import date
                    details["release_date"] = "2027-01-23"
                    for day in (20, 20, 21):
                        engine.run_generation(titles=[(3, True)], theme="COLOR", look=changed,
                                              local_day=date(2027, 1, day))
                    self.assertEqual(process.call_count, 4)
                    self.assertEqual(memory["3"]["availability_day"], "2027-01-21")
                    self.assertEqual(process.call_args.kwargs["availability_rows"][-1][1], "2 days left")
                    memory["3"]["ratings"] = {"imdb": "8.0"}
                    with patch.object(engine, "batch_ratings") as ratings:
                        for day in (21, 22):
                            engine.run_generation(titles=[(3, True)], theme="COLOR", look={"artworkOnly": True},
                                                  local_day=date(2027, 1, day))
                        ratings.return_value.assert_not_called()
                    self.assertEqual(process.call_count, 5)
                    self.assertEqual(memory["3"]["availability_day"], "")
                    self.assertEqual(memory["3"]["ratings"], {"imdb": "8.0"})


if __name__ == "__main__":
    unittest.main()
