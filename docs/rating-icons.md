# Rating icons

The Android and server renderers bundle the same rating artwork for offline use.
Service names, logos and award marks belong to their respective owners.

| Provider | Source |
| --- | --- |
| IMDb | [IMDb](https://www.imdb.com/) square site icon, retrieved via Google's favicon service |
| MDBList | [Site icon](https://mdblist.com/static/android-chrome-512x512.png) |
| Metacritic | [Site icon](https://www.metacritic.com/a/img/favicon.svg) |
| MyAnimeList | [Site icon](https://cdn.myanimelist.net/images/favicon.svg) |
| Roger Ebert | [RogerEbert.com](https://www.rogerebert.com/) favicon, retrieved via Google's favicon service |
| Rotten Tomatoes® | [Fresh](https://commons.wikimedia.org/wiki/File:Rotten_Tomatoes.svg), [Rotten](https://commons.wikimedia.org/wiki/File:Rotten_Tomatoes_rotten.svg), [Hot](https://commons.wikimedia.org/wiki/File:Rotten_Tomatoes_positive_audience.svg), [Stale](https://commons.wikimedia.org/wiki/File:Rotten_Tomatoes_negative_audience.svg) |
| Certified Fresh and Verified Hot | [Rotten Tomatoes score icons and licensing terms](https://www.rottentomatoes.com/help_desk/licensing) |

The [standard icons](https://www.rottentomatoes.com/about) change at 60%.
Certified Fresh uses the `fresh` flag on MDBList’s `tomatoes` rating.
For Verified Hot, Lobbycard checks the movie’s TMDB ID against
[Kometa’s list on MDBList](https://mdblist.com/lists/k0meta/verifiedhotmovies).
If that lookup fails, Lobbycard displays the standard audience icon.
The award list never supplies titles for rotation.

## Where to watch

The offline Android preview uses five 92 px TMDB provider images:
[Apple TV](https://image.tmdb.org/t/p/w92/aeDW7YrusPzEnc2KJIptzfdxR4F.png),
[Plex](https://image.tmdb.org/t/p/w92/c9uUCqNjgwqgv9K6NlwDpmDQSjg.png),
[Prime Video](https://image.tmdb.org/t/p/w92/hZcSuXWwGHuXFqlxbDa4Vg4ry3S.png),
[Disney+](https://image.tmdb.org/t/p/w92/iLCmLLMD70OxdD9URgc9pHUpwV.png) and
[Netflix](https://image.tmdb.org/t/p/w92/gkBLKY6aHLKHmlyUlZW21l6hW4X.png).
Actual offers and their logos come from regional JustWatch listings via TMDB.
