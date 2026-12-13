// Sends webhooks to a source of Postfly and measures how Postfly takes them: how many in a
// second, and how long an answer takes.
//
// By default every sender posts one webhook after another, as fast as Postfly answers. That
// finds the most that Postfly takes. With RATE, the webhooks are sent at that rate whatever
// the answers take, which shows the latency under a load that Postfly can carry.
//
// Settings, all from the environment:
//   SENDERS      how many send at the same time (50)
//   DURATION     for how long (60s)
//   RATE         webhooks in a second; 0 means as fast as the senders can (0)
//   POSTFLY_URL  where Postfly is (http://postfly:8080)
//   SOURCE       the slug of the source (loadtest)
import http from "k6/http"
import { check } from "k6"

const url = `${__ENV.POSTFLY_URL || "http://postfly:8080"}/in/${__ENV.SOURCE || "loadtest"}`
const senders = Number(__ENV.SENDERS || 50)
const rate = Number(__ENV.RATE || 0)
const duration = __ENV.DURATION || "60s"

const asFastAsPossible = { executor: "constant-vus", vus: senders, duration }
const atAFixedRate = {
  executor: "constant-arrival-rate",
  rate,
  timeUnit: "1s",
  duration,
  preAllocatedVUs: senders,
  // More senders join when the answers take so long that the rate would drop.
  maxVUs: senders * 10,
}

export const options = {
  discardResponseBodies: true,
  summaryTrendStats: ["avg", "med", "p(95)", "p(99)", "max"],
  scenarios: {
    ingest: rate > 0 ? atAFixedRate : asFastAsPossible,
  },
  thresholds: {
    // The run fails if Postfly did not accept every webhook.
    checks: ["rate==1"],
  },
}

// One id for the whole run, so that the webhooks of a second run are not taken for
// repetitions of the first.
export function setup() {
  return { run: Date.now().toString(36) }
}

export default function (data) {
  const id = `${data.run}-${__VU}-${__ITER}`
  const response = http.post(url, webhook(id), {
    headers: { "Content-Type": "application/json", "X-Event-Id": id },
  })
  check(response, { accepted: (r) => r.status === 200 })
}

// About 1 KB of JSON, as a payment or shop provider sends it. The id makes every body
// different.
function webhook(id) {
  return JSON.stringify({
    id: `evt_${id}`,
    type: "order.paid",
    created: Math.floor(Date.now() / 1000),
    livemode: false,
    data: {
      object: {
        id: `ord_${id}`,
        status: "paid",
        currency: "eur",
        amount_total: 12950,
        customer: {
          id: "cus_8f2k1m9x",
          email: "customer@shop.test",
          name: "A customer of the load test",
        },
        items: [
          { sku: "TSHIRT-ORANGE-M", name: "T-shirt, orange, M", quantity: 2, unit_amount: 2495 },
          { sku: "MUG-STONE", name: "Mug, stone", quantity: 1, unit_amount: 1490 },
          { sku: "STICKERS-10", name: "Stickers, pack of 10", quantity: 3, unit_amount: 490 },
          { sku: "SHIPPING-EU", name: "Shipping within the EU", quantity: 1, unit_amount: 5000 },
        ],
        shipping_address: {
          line1: "1 Test Street",
          postal_code: "11000",
          city: "Testville",
          country: "RS",
        },
        metadata: { channel: "web", campaign: "load-test", note: "x".repeat(200) },
      },
    },
  })
}
