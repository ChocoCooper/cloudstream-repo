// use an integer for version numbers
version = 1


cloudstream {
    authors = listOf("ChocoCooper")
    description = "Watch BiggBoss Season 10 Live [24x7]"

    /**
    * Status int as the following:
    * 0: Down
    * 1: Ok
    * 2: Slow
    * 3: Beta only
    * */
    status = 1 // will be 3 if unspecified

    tvTypes = listOf(
        "Live"
    )
    language = "ta"
    iconUrl = "https://static.wikia.nocookie.net/bigbrother/images/0/01/Tamil10_Logo.png"
    isCrossPlatform = false
}
