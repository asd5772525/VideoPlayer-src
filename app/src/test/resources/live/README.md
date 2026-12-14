# 只给沙箱联网集成测试用的书源（不打包进 App、不是推荐）

两个公有领域图书馆，用来证明规则引擎在真实网页上能跑通（`V160LiveTest`，默认跳过，`-Pvp.live=true` 才运行）。
遵守 robots.txt：维基文库禁止 `/w/api.php` 搜索和 `Special:Search`（并要求 Crawl-delay 5 秒），所以「搜索」直接打开作品页
（`/wiki/书名`，借 bookUrlPattern 按详情页解析）；古腾堡禁止 `/ebooks/search`，所以搜索用按首字母浏览的书名页 + JS 过滤。
