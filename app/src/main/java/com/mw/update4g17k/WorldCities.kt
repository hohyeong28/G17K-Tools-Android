package com.mw.update4g17k

import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

internal data class ClockPlace(
    val name: String, val english: String, val country: String, val zoneId: String
) {
    val zone: TimeZone by lazy { TimeZone.getTimeZone(zoneId) }

    fun city(now: Long, id: Int = 0) = WatchCity(id, name, offsetAt(now))

    fun offsetAt(now: Long): Int {
        val millis = zone.getOffset(now)
        check(millis % 900_000 == 0) { "워치에서 지원하지 않는 시차입니다." }
        return millis / 900_000
    }

    fun matches(query: String) = searchText.contains(fold(query))

    private val searchText = fold("$name $english $country $zoneId")

    private fun fold(s: String) = s.trim().replace(" ", "").lowercase(Locale.ROOT)
}

internal fun offsetText(offset: Int): String =
    String.format(Locale.US, "UTC%s%02d:%02d", if (offset < 0) "-" else "+",
        abs(offset) / 4, 15 * (abs(offset) % 4))

// Use explicit Korean names for the watch. Never silently map an unknown IANA zone to GMT.
internal val clockPlaces: List<ClockPlace> by lazy {
    val supported = TimeZone.getAvailableIDs().toHashSet()
    val cities = """
서울|Seoul|대한민국 Korea|Asia/Seoul
도쿄|Tokyo|일본 Japan|Asia/Tokyo
베이징|Beijing|중국 China|Asia/Shanghai
뉴욕|New York|미국 USA|America/New_York
런던|London|영국 UK|Europe/London
파리|Paris|프랑스 France|Europe/Paris
로스앤젤레스|Los Angeles|미국 USA|America/Los_Angeles
시드니|Sydney|호주 Australia|Australia/Sydney
싱가포르|Singapore|싱가포르 Singapore|Asia/Singapore
방콕|Bangkok|태국 Thailand|Asia/Bangkok
부산|Busan|대한민국 Korea|Asia/Seoul
오사카|Osaka|일본 Japan|Asia/Tokyo
후쿠오카|Fukuoka|일본 Japan|Asia/Tokyo
삿포로|Sapporo|일본 Japan|Asia/Tokyo
상하이|Shanghai|중국 China|Asia/Shanghai
칭다오|Qingdao|중국 China|Asia/Shanghai
광저우|Guangzhou|중국 China|Asia/Shanghai
선전|Shenzhen|중국 China|Asia/Shanghai
홍콩|Hong Kong|홍콩 Hong Kong|Asia/Hong_Kong
마카오|Macau|마카오 Macau|Asia/Macau
타이베이|Taipei|대만 Taiwan|Asia/Taipei
하노이|Hanoi|베트남 Vietnam|Asia/Ho_Chi_Minh
다낭|Da Nang|베트남 Vietnam|Asia/Ho_Chi_Minh
호찌민|Ho Chi Minh|베트남 Vietnam|Asia/Ho_Chi_Minh
마닐라|Manila|필리핀 Philippines|Asia/Manila
세부|Cebu|필리핀 Philippines|Asia/Manila
치앙마이|Chiang Mai|태국 Thailand|Asia/Bangkok
푸껫|Phuket|태국 Thailand|Asia/Bangkok
비엔티안|Vientiane|라오스 Laos|Asia/Vientiane
프놈펜|Phnom Penh|캄보디아 Cambodia|Asia/Phnom_Penh
쿠알라룸푸르|Kuala Lumpur|말레이시아 Malaysia|Asia/Kuala_Lumpur
자카르타|Jakarta|인도네시아 Indonesia|Asia/Jakarta
발리|Bali|인도네시아 Indonesia|Asia/Makassar
울란바토르|Ulaanbaatar|몽골 Mongolia|Asia/Ulaanbaatar
뉴델리|New Delhi|인도 India|Asia/Kolkata
뭄바이|Mumbai|인도 India|Asia/Kolkata
카트만두|Kathmandu|네팔 Nepal|Asia/Kathmandu
콜롬보|Colombo|스리랑카 Sri Lanka|Asia/Colombo
다카|Dhaka|방글라데시 Bangladesh|Asia/Dhaka
양곤|Yangon|미얀마 Myanmar|Asia/Rangoon
카라치|Karachi|파키스탄 Pakistan|Asia/Karachi
타슈켄트|Tashkent|우즈베키스탄 Uzbekistan|Asia/Tashkent
알마티|Almaty|카자흐스탄 Kazakhstan|Asia/Almaty
두바이|Dubai|아랍에미리트 UAE|Asia/Dubai
아부다비|Abu Dhabi|아랍에미리트 UAE|Asia/Dubai
도하|Doha|카타르 Qatar|Asia/Qatar
리야드|Riyadh|사우디아라비아 Saudi Arabia|Asia/Riyadh
테헤란|Tehran|이란 Iran|Asia/Tehran
예루살렘|Jerusalem|이스라엘 Israel|Asia/Jerusalem
이스탄불|Istanbul|튀르키예 Turkey|Europe/Istanbul
모스크바|Moscow|러시아 Russia|Europe/Moscow
블라디보스토크|Vladivostok|러시아 Russia|Asia/Vladivostok
더블린|Dublin|아일랜드 Ireland|Europe/Dublin
베를린|Berlin|독일 Germany|Europe/Berlin
프랑크푸르트|Frankfurt|독일 Germany|Europe/Berlin
뮌헨|Munich|독일 Germany|Europe/Berlin
마드리드|Madrid|스페인 Spain|Europe/Madrid
바르셀로나|Barcelona|스페인 Spain|Europe/Madrid
리스본|Lisbon|포르투갈 Portugal|Europe/Lisbon
로마|Rome|이탈리아 Italy|Europe/Rome
밀라노|Milan|이탈리아 Italy|Europe/Rome
취리히|Zurich|스위스 Switzerland|Europe/Zurich
빈|Vienna|오스트리아 Austria|Europe/Vienna
암스테르담|Amsterdam|네덜란드 Netherlands|Europe/Amsterdam
브뤼셀|Brussels|벨기에 Belgium|Europe/Brussels
프라하|Prague|체코 Czechia|Europe/Prague
바르샤바|Warsaw|폴란드 Poland|Europe/Warsaw
부다페스트|Budapest|헝가리 Hungary|Europe/Budapest
스톡홀름|Stockholm|스웨덴 Sweden|Europe/Stockholm
오슬로|Oslo|노르웨이 Norway|Europe/Oslo
코펜하겐|Copenhagen|덴마크 Denmark|Europe/Copenhagen
헬싱키|Helsinki|핀란드 Finland|Europe/Helsinki
레이캬비크|Reykjavik|아이슬란드 Iceland|Atlantic/Reykjavik
아테네|Athens|그리스 Greece|Europe/Athens
카이로|Cairo|이집트 Egypt|Africa/Cairo
케이프타운|Cape Town|남아프리카공화국 South Africa|Africa/Johannesburg
요하네스버그|Johannesburg|남아프리카공화국 South Africa|Africa/Johannesburg
나이로비|Nairobi|케냐 Kenya|Africa/Nairobi
카사블랑카|Casablanca|모로코 Morocco|Africa/Casablanca
라고스|Lagos|나이지리아 Nigeria|Africa/Lagos
멜버른|Melbourne|호주 Australia|Australia/Melbourne
브리즈번|Brisbane|호주 Australia|Australia/Brisbane
퍼스|Perth|호주 Australia|Australia/Perth
애들레이드|Adelaide|호주 Australia|Australia/Adelaide
다윈|Darwin|호주 Australia|Australia/Darwin
오클랜드|Auckland|뉴질랜드 New Zealand|Pacific/Auckland
웰링턴|Wellington|뉴질랜드 New Zealand|Pacific/Auckland
괌|Guam|미국 USA|Pacific/Guam
사이판|Saipan|미국 USA|Pacific/Saipan
호놀룰루|Honolulu|미국 USA|Pacific/Honolulu
앵커리지|Anchorage|미국 USA|America/Anchorage
샌프란시스코|San Francisco|미국 USA|America/Los_Angeles
샌디에이고|San Diego|미국 USA|America/Los_Angeles
시애틀|Seattle|미국 USA|America/Los_Angeles
라스베이거스|Las Vegas|미국 USA|America/Los_Angeles
피닉스|Phoenix|미국 USA|America/Phoenix
덴버|Denver|미국 USA|America/Denver
시카고|Chicago|미국 USA|America/Chicago
댈러스|Dallas|미국 USA|America/Chicago
휴스턴|Houston|미국 USA|America/Chicago
애틀랜타|Atlanta|미국 USA|America/New_York
보스턴|Boston|미국 USA|America/New_York
워싱턴 DC|Washington DC|미국 USA|America/New_York
마이애미|Miami|미국 USA|America/New_York
토론토|Toronto|캐나다 Canada|America/Toronto
밴쿠버|Vancouver|캐나다 Canada|America/Vancouver
몬트리올|Montreal|캐나다 Canada|America/Toronto
캘거리|Calgary|캐나다 Canada|America/Edmonton
멕시코시티|Mexico City|멕시코 Mexico|America/Mexico_City
상파울루|Sao Paulo|브라질 Brazil|America/Sao_Paulo
리우데자네이루|Rio de Janeiro|브라질 Brazil|America/Sao_Paulo
부에노스아이레스|Buenos Aires|아르헨티나 Argentina|America/Argentina/Buenos_Aires
리마|Lima|페루 Peru|America/Lima
보고타|Bogota|콜롬비아 Colombia|America/Bogota
산티아고|Santiago|칠레 Chile|America/Santiago
"""
    cities.trim().lines().map { line ->
        val (ko, en, country, zone) = line.split('|')
        ClockPlace(ko, en, country, zone)
    }.filter { it.zoneId in supported }
}
