package interviewer.inw.assessment;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps real companies, apps and brands (Spotify, Netflix, Uber, ...) out of the questions. The plan gives every story
 * an invented company name from {@link #INVENTED}, the prompts forbid real ones, and whatever the model still writes
 * is replaced here by an invented name, so no candidate ever sees one.
 *
 * <p>Technology named after a company is not a brand mention and is kept: Amazon S3, Netflix Eureka, Google Guava,
 * Microsoft SQL Server, an uber-jar.
 */
final class RealNames {

    /** Invented company names, one word each, so they also fit inside identifiers such as {@code BrightwaveClient}. */
    static final List<String> INVENTED = List.of(
            "Brightwave", "Northpeak", "Lumora", "Quillon", "Vantora", "Copperleaf", "Tidepool", "Harborline",
            "Fernbrook", "Zephyrix", "Orbitly", "Cindral", "Mavelo", "Pinegate", "Glimmerly", "Redcliff",
            "Silverloom", "Bluequay", "Ambervale", "Kestrelo", "Moonbridge", "Driftwell", "Solvanta", "Granitex");

    private static final Pattern REAL = Pattern.compile("\\b(?:"
            // Streaming, social and media
            + "Spotify|Netflix(?!\\s+(?:Eureka|Hystrix|Zuul|Ribbon|OSS|Conductor))|YouTube|Youtube|Hulu|Disney\\+?"
            + "|Deezer|SoundCloud|Twitch|Apple Music|iTunes|Facebook|Instagram|WhatsApp|Twitter|TikTok|Snapchat"
            + "|Pinterest|Reddit|LinkedIn|WeChat"
            // Travel, rides and delivery
            + "|Uber(?![\\s-]?(?:jar|JAR|Jar))|Lyft|Airbnb|Booking\\.com|Expedia|Ryanair|Lufthansa|Turkish Airlines"
            + "|Deliveroo|DoorDash|Instacart|Glovo|Getir|Yemeksepeti"
            // Shopping and payments
            + "|Amazon(?!\\s+(?:S3|SQS|SNS|Web Services|DynamoDB|RDS|Kinesis|EC2|Aurora|Corretto|Linux|MQ|ECS|EKS"
            + "|Lambda|CloudWatch))|eBay|Alibaba|AliExpress|Shopify|Zalando|Walmart|IKEA|Trendyol|Hepsiburada"
            + "|PayPal|Paypal|Stripe|Revolut|Monzo|Klarna|Venmo|Coinbase|Binance|Robinhood"
            // Other big names
            + "|Google(?!\\s+(?:Guava|Guice|Cloud|Gson|Java|Protocol|Truth|Error Prone|Kubernetes|Jib))"
            + "|Microsoft(?!\\s+(?:SQL|Azure))|Dropbox|Tesla|Starbucks|McDonald's|Vodafone|Turkcell"
            + ")");

    private RealNames() {
    }

    static boolean contains(String text) {
        return text != null && REAL.matcher(text).find();
    }

    /**
     * The text with every real name replaced by an invented one. A real name always gets the same invented name, so
     * a story, its question and its answers stay consistent.
     */
    static String replace(String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = REAL.matcher(text);
        StringBuilder replaced = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(replaced, Matcher.quoteReplacement(inventedFor(matcher.group())));
        }
        matcher.appendTail(replaced);
        return replaced.toString();
    }

    private static String inventedFor(String realName) {
        return INVENTED.get(Math.floorMod(realName.toLowerCase(Locale.ROOT).hashCode(), INVENTED.size()));
    }
}
