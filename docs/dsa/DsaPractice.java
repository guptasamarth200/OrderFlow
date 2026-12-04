import java.util.*;

/**
 * DSA practice set connected to OrderFlow. Explanations live in docs/DSA_MAPPING.md (section D).
 * Every method is self-checked in main().
 *
 * Run (Java 17+):  java docs/dsa/DsaPractice.java
 */
public class DsaPractice {

    // =====================================================================================
    // HASHMAP
    // =====================================================================================

    /** P1 - Two Sum (LC 1). "Which two order sizes add up exactly to the requested quantity?" O(n) time, O(n) space. */
    static int[] twoSum(int[] nums, int target) {
        Map<Integer, Integer> seen = new HashMap<>();           // value -> index
        for (int i = 0; i < nums.length; i++) {
            Integer j = seen.get(target - nums[i]);
            if (j != null) return new int[]{j, i};
            seen.put(nums[i], i);
        }
        return new int[0];
    }

    /** P2 - LRU Cache (LC 146). HashMap + doubly linked list, O(1) get/put. Idea for a bounded idempotency-key cache. */
    static final class LruCache<K, V> {
        private static final class Node<K, V> {
            final K key; V value; Node<K, V> prev, next;
            Node(K key, V value) { this.key = key; this.value = value; }
        }
        private final int capacity;
        private final Map<K, Node<K, V>> map = new HashMap<>();
        private final Node<K, V> head = new Node<>(null, null), tail = new Node<>(null, null); // sentinels

        LruCache(int capacity) { this.capacity = capacity; head.next = tail; tail.prev = head; }

        V get(K key) {
            Node<K, V> n = map.get(key);
            if (n == null) return null;
            unlink(n); addFront(n);                               // mark as most recently used
            return n.value;
        }

        void put(K key, V value) {
            Node<K, V> n = map.get(key);
            if (n != null) { n.value = value; unlink(n); addFront(n); return; }
            if (map.size() == capacity) { Node<K, V> lru = tail.prev; unlink(lru); map.remove(lru.key); }
            n = new Node<>(key, value);
            map.put(key, n);
            addFront(n);
        }

        private void unlink(Node<K, V> n) { n.prev.next = n.next; n.next.prev = n.prev; }
        private void addFront(Node<K, V> n) { n.next = head.next; n.prev = head; head.next.prev = n; head.next = n; }
    }

    /** P3 - Net position per user from a list of trades (custom). Map.merge. O(t) time, O(u) space. */
    record SimpleTrade(String buyer, String seller, long quantity) { }

    static Map<String, Long> netPositions(List<SimpleTrade> trades) {
        Map<String, Long> net = new HashMap<>();
        for (SimpleTrade t : trades) {
            net.merge(t.buyer(), t.quantity(), Long::sum);
            net.merge(t.seller(), -t.quantity(), Long::sum);
        }
        return net;
    }

    // =====================================================================================
    // SORTING
    // =====================================================================================

    /** P4 - Merge Intervals (LC 56). "Merge overlapping trading-halt windows." O(n log n). */
    static int[][] mergeIntervals(int[][] intervals) {
        int[][] sorted = intervals.clone();
        Arrays.sort(sorted, Comparator.comparingInt(a -> a[0]));
        List<int[]> out = new ArrayList<>();
        for (int[] cur : sorted) {
            if (out.isEmpty() || out.get(out.size() - 1)[1] < cur[0]) out.add(cur.clone());
            else out.get(out.size() - 1)[1] = Math.max(out.get(out.size() - 1)[1], cur[1]);
        }
        return out.toArray(new int[0][]);
    }

    /** P5 - Sort resting orders by price-time priority (custom). Bids: price DESC, then time ASC. O(n log n), stable. */
    record RestingOrder(String id, boolean buy, long price, long timestamp) { }

    static List<RestingOrder> priceTimePriority(List<RestingOrder> orders, boolean buySide) {
        Comparator<RestingOrder> byPrice = Comparator.comparingLong(RestingOrder::price);
        if (buySide) byPrice = byPrice.reversed();
        List<RestingOrder> copy = new ArrayList<>(orders);
        copy.sort(byPrice.thenComparingLong(RestingOrder::timestamp));
        return copy;
    }

    // =====================================================================================
    // BINARY SEARCH
    // =====================================================================================

    /** P6 - Search Insert Position (LC 35). "Where does a new price level go in a sorted price ladder?" O(log n). */
    static int searchInsert(int[] sortedPrices, int price) {
        int lo = 0, hi = sortedPrices.length;                     // answer in [lo, hi]
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;                         // avoids int overflow
            if (sortedPrices[mid] < price) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    /** P7 - Capacity to Ship Packages Within D Days (LC 1011) = binary search on the answer.
     *  "Smallest settlement batch size so all trades settle in D batches, in order." O(n log(sum)). */
    static int minBatchCapacity(int[] weights, int days) {
        int lo = Arrays.stream(weights).max().orElse(0), hi = Arrays.stream(weights).sum();
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            if (batchesNeeded(weights, mid) <= days) hi = mid; else lo = mid + 1;
        }
        return lo;
    }

    private static int batchesNeeded(int[] weights, int capacity) {
        int batches = 1, load = 0;
        for (int w : weights) {
            if (load + w > capacity) { batches++; load = 0; }
            load += w;
        }
        return batches;
    }

    // =====================================================================================
    // SLIDING WINDOW
    // =====================================================================================

    /** P8 - Moving Average from Data Stream (LC 346). "Ticker average of the last N trade prices." O(1) per update. */
    static final class MovingAverage {
        private final ArrayDeque<Integer> window = new ArrayDeque<>();
        private final int size;
        private long sum;
        MovingAverage(int size) { this.size = size; }
        double next(int value) {
            window.addLast(value);
            sum += value;
            if (window.size() > size) sum -= window.removeFirst();
            return (double) sum / window.size();
        }
    }

    /** P9 - Sliding Window Maximum (LC 239). "Highest price in each window of k trades." Monotonic deque, O(n). */
    static int[] maxSlidingWindow(int[] prices, int k) {
        int[] out = new int[prices.length - k + 1];
        ArrayDeque<Integer> idx = new ArrayDeque<>();             // indices, prices strictly decreasing
        for (int i = 0; i < prices.length; i++) {
            if (!idx.isEmpty() && idx.peekFirst() <= i - k) idx.pollFirst();             // left the window
            while (!idx.isEmpty() && prices[idx.peekLast()] <= prices[i]) idx.pollLast(); // can never be max again
            idx.addLast(i);
            if (i >= k - 1) out[i - k + 1] = prices[idx.peekFirst()];
        }
        return out;
    }

    // =====================================================================================
    // TWO POINTERS
    // =====================================================================================

    /** P10 - Crossing volume of two sorted books (custom; this IS OrderBook.add for a batch auction).
     *  bids sorted price DESC, asks sorted price ASC, each row = {price, qty}. O(b + a). */
    static long crossedVolume(long[][] bids, long[][] asks) {
        long[] bidQty = Arrays.stream(bids).mapToLong(r -> r[1]).toArray();
        long[] askQty = Arrays.stream(asks).mapToLong(r -> r[1]).toArray();
        int i = 0, j = 0;
        long matched = 0;
        while (i < bids.length && j < asks.length && bids[i][0] >= asks[j][0]) {
            long q = Math.min(bidQty[i], askQty[j]);
            matched += q;
            bidQty[i] -= q;
            askQty[j] -= q;
            if (bidQty[i] == 0) i++;
            if (askQty[j] == 0) j++;
        }
        return matched;
    }

    /** P11 - Merge two time-sorted trade streams (LC 88 / merge step of merge sort). O(a + b). */
    static long[] mergeSorted(long[] a, long[] b) {
        long[] out = new long[a.length + b.length];
        int i = 0, j = 0, k = 0;
        while (i < a.length && j < b.length) out[k++] = a[i] <= b[j] ? a[i++] : b[j++];  // <= keeps it stable
        while (i < a.length) out[k++] = a[i++];
        while (j < b.length) out[k++] = b[j++];
        return out;
    }

    // =====================================================================================
    // STACK & QUEUE
    // =====================================================================================

    /** P12 - Online Stock Span (LC 901). Monotonic stack, amortised O(1) per price. */
    static final class StockSpanner {
        private final Deque<int[]> stack = new ArrayDeque<>();    // {price, span}, prices strictly decreasing
        int next(int price) {
            int span = 1;
            while (!stack.isEmpty() && stack.peek()[0] <= price) span += stack.pop()[1];
            stack.push(new int[]{price, span});
            return span;
        }
    }

    /** P13 - Number of Recent Calls (LC 933) = sliding-log rate limiter (the gateway uses a Redis token bucket). */
    static final class RecentCounter {
        private final ArrayDeque<Integer> calls = new ArrayDeque<>();
        int ping(int t) {
            calls.addLast(t);
            while (calls.peekFirst() < t - 3000) calls.pollFirst();
            return calls.size();
        }
    }

    // =====================================================================================
    // TREES (TreeMap = red-black tree, the same structure OrderBook uses)
    // =====================================================================================

    /** P14 - Stock Price Fluctuation (LC 2034). Corrections allowed. TreeMap<price,count> for O(log n) min/max. */
    static final class StockPrice {
        private final Map<Integer, Integer> priceAt = new HashMap<>();
        private final TreeMap<Integer, Integer> priceCount = new TreeMap<>();
        private int latest;

        void update(int timestamp, int price) {
            Integer old = priceAt.put(timestamp, price);
            if (old != null && priceCount.merge(old, -1, Integer::sum) == 0) priceCount.remove(old);
            priceCount.merge(price, 1, Integer::sum);
            latest = Math.max(latest, timestamp);
        }
        int current() { return priceAt.get(latest); }
        int maximum() { return priceCount.lastKey(); }
        int minimum() { return priceCount.firstKey(); }
    }

    /** P15 - My Calendar I (LC 729). floorEntry/ceilingKey: "can this maintenance window be booked?" O(log n). */
    static final class MyCalendar {
        private final TreeMap<Integer, Integer> bookings = new TreeMap<>(); // start -> end (half-open)
        boolean book(int start, int end) {
            Map.Entry<Integer, Integer> before = bookings.floorEntry(start);
            Integer after = bookings.ceilingKey(start);
            if ((before != null && before.getValue() > start) || (after != null && after < end)) return false;
            bookings.put(start, end);
            return true;
        }
    }

    // =====================================================================================
    // GRAPHS
    // =====================================================================================

    /** P16 - Topological sort, Kahn's algorithm (LC 210). Startup order from docker-compose depends_on.
     *  Empty result = cycle = the same check a DB uses to detect a deadlock in its wait-for graph. O(V + E). */
    static List<String> startupOrder(Map<String, List<String>> dependsOn) {
        Map<String, Integer> inDegree = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        dependsOn.forEach((service, deps) -> {
            inDegree.putIfAbsent(service, 0);
            for (String d : deps) {
                inDegree.putIfAbsent(d, 0);
                inDegree.merge(service, 1, Integer::sum);
                dependents.computeIfAbsent(d, k -> new ArrayList<>()).add(service);
            }
        });
        ArrayDeque<String> ready = new ArrayDeque<>();
        inDegree.forEach((s, d) -> { if (d == 0) ready.add(s); });
        List<String> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            String s = ready.poll();
            order.add(s);
            for (String next : dependents.getOrDefault(s, List.of()))
                if (inDegree.merge(next, -1, Integer::sum) == 0) ready.add(next);
        }
        return order.size() == inDegree.size() ? order : List.of();
    }

    /** P17 - Evaluate Division (LC 399) = currency conversion through a rate graph (BTC-USD, ETH-BTC -> ETH-USD).
     *  DFS per query, O(V + E) per query. Returns -1 if no path. */
    static double[] convert(List<String[]> pairs, double[] rates, List<String[]> queries) {
        Map<String, Map<String, Double>> graph = new HashMap<>();
        for (int i = 0; i < pairs.size(); i++) {
            String a = pairs.get(i)[0], b = pairs.get(i)[1];
            graph.computeIfAbsent(a, k -> new HashMap<>()).put(b, rates[i]);       // 1 a = rate b
            graph.computeIfAbsent(b, k -> new HashMap<>()).put(a, 1.0 / rates[i]);
        }
        double[] out = new double[queries.size()];
        for (int i = 0; i < queries.size(); i++)
            out[i] = dfs(graph, queries.get(i)[0], queries.get(i)[1], new HashSet<>());
        return out;
    }

    private static double dfs(Map<String, Map<String, Double>> g, String from, String to, Set<String> visited) {
        if (!g.containsKey(from) || !g.containsKey(to)) return -1;
        if (from.equals(to)) return 1;
        visited.add(from);
        for (var edge : g.get(from).entrySet()) {
            if (visited.contains(edge.getKey())) continue;
            double rest = dfs(g, edge.getKey(), to, visited);
            if (rest != -1) return edge.getValue() * rest;
        }
        return -1;
    }

    // =====================================================================================
    // HEAP
    // =====================================================================================

    /** P18 - Number of Orders in the Backlog (LC 1801). A matching engine built on two heaps.
     *  orders[i] = {price, amount, type} with type 0 = buy, 1 = sell. O(n log n). */
    static int backlog(int[][] orders) {
        PriorityQueue<int[]> buys = new PriorityQueue<>((a, b) -> Integer.compare(b[0], a[0]));  // max-heap by price
        PriorityQueue<int[]> sells = new PriorityQueue<>((a, b) -> Integer.compare(a[0], b[0])); // min-heap by price
        for (int[] o : orders) {
            int price = o[0], amount = o[1];
            boolean buy = o[2] == 0;
            PriorityQueue<int[]> opposite = buy ? sells : buys;
            while (amount > 0 && !opposite.isEmpty()
                    && (buy ? opposite.peek()[0] <= price : opposite.peek()[0] >= price)) {
                int[] best = opposite.peek();
                int q = Math.min(amount, best[1]);
                amount -= q;
                best[1] -= q;                                    // safe: heap key is price, not amount
                if (best[1] == 0) opposite.poll();
            }
            if (amount > 0) (buy ? buys : sells).offer(new int[]{price, amount});
        }
        long total = 0;
        for (int[] b : buys) total += b[1];
        for (int[] s : sells) total += s[1];
        return (int) (total % 1_000_000_007);
    }

    /** P19 - Top K Frequent (LC 347). "Top k most traded symbols." Min-heap of size k: O(n log k). */
    static List<String> topKSymbols(List<String> tradeSymbols, int k) {
        Map<String, Integer> count = new HashMap<>();
        tradeSymbols.forEach(s -> count.merge(s, 1, Integer::sum));
        PriorityQueue<Map.Entry<String, Integer>> heap = new PriorityQueue<>(Map.Entry.comparingByValue());
        for (var e : count.entrySet()) {
            heap.offer(e);
            if (heap.size() > k) heap.poll();                     // drop the least frequent
        }
        List<String> out = new ArrayList<>();
        while (!heap.isEmpty()) out.add(heap.poll().getKey());
        Collections.reverse(out);
        return out;
    }

    // =====================================================================================
    // GREEDY & DYNAMIC PROGRAMMING
    // =====================================================================================

    /** P20 - Best Time to Buy and Sell Stock (LC 121). Greedy: track the minimum so far. O(n), O(1). */
    static int maxProfitOnce(int[] prices) {
        int min = Integer.MAX_VALUE, best = 0;
        for (int p : prices) {
            min = Math.min(min, p);
            best = Math.max(best, p - min);
        }
        return best;
    }

    /** P21 - Buy/Sell with Transaction Fee (LC 714). State DP: hold / cash. O(n), O(1). Fee = exchange fee. */
    static int maxProfitWithFee(int[] prices, int fee) {
        long cash = 0, hold = Long.MIN_VALUE / 2;
        for (int p : prices) {
            long newCash = Math.max(cash, hold + p - fee);       // sell today (pay fee) or do nothing
            long newHold = Math.max(hold, cash - p);             // buy today or keep holding
            cash = newCash;
            hold = newHold;
        }
        return (int) cash;
    }

    /** P22 - Coin Change (LC 322). "Fewest lots to fill a quantity exactly, given allowed lot sizes." O(amount * lots). */
    static int minLots(int[] lotSizes, int quantity) {
        int[] dp = new int[quantity + 1];
        Arrays.fill(dp, Integer.MAX_VALUE);
        dp[0] = 0;
        for (int q = 1; q <= quantity; q++)
            for (int lot : lotSizes)
                if (lot <= q && dp[q - lot] != Integer.MAX_VALUE) dp[q] = Math.min(dp[q], dp[q - lot] + 1);
        return dp[quantity] == Integer.MAX_VALUE ? -1 : dp[quantity];
    }

    /** P23 - Greedy matching counter-example: why greedy fails for P22. Returns greedy (largest-lot-first) result. */
    static int greedyLots(int[] lotSizes, int quantity) {
        int[] sorted = lotSizes.clone();
        Arrays.sort(sorted);
        int count = 0;
        for (int i = sorted.length - 1; i >= 0 && quantity > 0; i--) {
            count += quantity / sorted[i];
            quantity %= sorted[i];
        }
        return quantity == 0 ? count : -1;
    }

    // =====================================================================================
    // CHECKS
    // =====================================================================================

    private static int checks = 0;

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError("FAILED: " + name);
        checks++;
    }

    public static void main(String[] args) {
        check(Arrays.equals(twoSum(new int[]{2, 7, 11, 15}, 9), new int[]{0, 1}), "P1 two sum");

        LruCache<String, Integer> lru = new LruCache<>(2);
        lru.put("a", 1); lru.put("b", 2); lru.get("a"); lru.put("c", 3);
        check(lru.get("b") == null && lru.get("a") == 1 && lru.get("c") == 3, "P2 LRU evicts least recently used");

        Map<String, Long> net = netPositions(List.of(new SimpleTrade("B", "S", 5), new SimpleTrade("S", "C", 2)));
        check(net.get("B") == 5 && net.get("S") == -3 && net.get("C") == -2, "P3 net positions");

        check(Arrays.deepEquals(mergeIntervals(new int[][]{{8, 10}, {1, 3}, {2, 6}, {15, 18}}),
                new int[][]{{1, 6}, {8, 10}, {15, 18}}), "P4 merge intervals");

        List<RestingOrder> bids = priceTimePriority(List.of(
                new RestingOrder("late100", true, 100, 5), new RestingOrder("p99", true, 99, 1),
                new RestingOrder("early100", true, 100, 2)), true);
        check(bids.get(0).id().equals("early100") && bids.get(1).id().equals("late100") && bids.get(2).id().equals("p99"), "P5 price-time");

        check(searchInsert(new int[]{1, 3, 5, 6}, 5) == 2 && searchInsert(new int[]{1, 3, 5, 6}, 2) == 1
                && searchInsert(new int[]{1, 3, 5, 6}, 7) == 4, "P6 search insert");
        check(minBatchCapacity(new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, 5) == 15, "P7 ship within days");

        MovingAverage ma = new MovingAverage(3);
        check(ma.next(1) == 1.0 && ma.next(10) == 5.5 && Math.abs(ma.next(3) - 14.0 / 3) < 1e-9 && ma.next(5) == 6.0, "P8 moving average");
        check(Arrays.equals(maxSlidingWindow(new int[]{1, 3, -1, -3, 5, 3, 6, 7}, 3), new int[]{3, 3, 5, 5, 6, 7}), "P9 window max");

        check(crossedVolume(new long[][]{{101, 2}, {100, 3}, {99, 5}}, new long[][]{{99, 1}, {100, 2}, {102, 4}}) == 3, "P10 crossed volume");
        check(Arrays.equals(mergeSorted(new long[]{1, 4, 9}, new long[]{2, 4, 10, 11}), new long[]{1, 2, 4, 4, 9, 10, 11}), "P11 merge");

        StockSpanner span = new StockSpanner();
        int[] spans = Arrays.stream(new int[]{100, 80, 60, 70, 60, 75, 85}).map(span::next).toArray();
        check(Arrays.equals(spans, new int[]{1, 1, 1, 2, 1, 4, 6}), "P12 stock span");

        RecentCounter rc = new RecentCounter();
        check(rc.ping(1) == 1 && rc.ping(100) == 2 && rc.ping(3001) == 3 && rc.ping(3002) == 3, "P13 recent calls");

        StockPrice sp = new StockPrice();
        sp.update(1, 10); sp.update(2, 5);
        check(sp.current() == 5 && sp.maximum() == 10, "P14a");
        sp.update(1, 3);
        check(sp.maximum() == 5, "P14b correction removes old max");
        sp.update(4, 2);
        check(sp.minimum() == 2 && sp.current() == 2, "P14c");

        MyCalendar cal = new MyCalendar();
        check(cal.book(10, 20) && !cal.book(15, 25) && cal.book(20, 30), "P15 calendar");

        Map<String, List<String>> compose = new LinkedHashMap<>();
        compose.put("discovery-server", List.of("config-server"));
        compose.put("api-gateway", List.of("discovery-server", "redis"));
        compose.put("wallet-service", List.of("wallet-db", "kafka", "discovery-server"));
        compose.put("order-service", List.of("order-db", "wallet-service", "kafka", "discovery-server"));
        compose.put("kafka", List.of("zookeeper"));
        List<String> order = startupOrder(compose);
        check(order.indexOf("config-server") < order.indexOf("discovery-server")
                && order.indexOf("wallet-service") < order.indexOf("order-service")
                && order.indexOf("zookeeper") < order.indexOf("kafka"), "P16 topological order");
        check(startupOrder(Map.of("txA", List.of("txB"), "txB", List.of("txA"))).isEmpty(), "P16 cycle = deadlock detected");

        double[] fx = convert(List.of(new String[]{"BTC", "USD"}, new String[]{"ETH", "BTC"}), new double[]{65000, 0.05},
                List.of(new String[]{"ETH", "USD"}, new String[]{"USD", "ETH"}, new String[]{"ETH", "SOL"}));
        check(Math.abs(fx[0] - 3250) < 1e-6 && Math.abs(fx[1] - 1.0 / 3250) < 1e-12 && fx[2] == -1, "P17 conversion");

        check(backlog(new int[][]{{10, 5, 0}, {15, 2, 1}, {25, 1, 1}, {30, 4, 0}}) == 6, "P18a backlog");
        check(backlog(new int[][]{{7, 1_000_000_000, 1}, {15, 3, 0}, {5, 999_999_995, 0}, {5, 1, 1}}) == 999_999_984, "P18b backlog mod");

        check(topKSymbols(List.of("BTC", "ETH", "BTC", "SOL", "BTC", "ETH"), 2).equals(List.of("BTC", "ETH")), "P19 top k");

        check(maxProfitOnce(new int[]{7, 1, 5, 3, 6, 4}) == 5, "P20 greedy profit");
        check(maxProfitWithFee(new int[]{1, 3, 2, 8, 4, 9}, 2) == 8, "P21 DP with fee");
        check(minLots(new int[]{1, 2, 5}, 11) == 3 && minLots(new int[]{2}, 3) == -1, "P22 min lots");
        check(greedyLots(new int[]{1, 3, 4}, 6) == 3 && minLots(new int[]{1, 3, 4}, 6) == 2, "P23 greedy is not optimal (4+1+1 vs 3+3)");

        System.out.println("DsaPractice: all " + checks + " checks passed");
    }
}
