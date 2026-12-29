# Provider stand-in: tester guide

The standalone provider answers over Kafka with invented hotels. Testers choose a case by what they search, open or book. The [setup guide](../README.md) explains how to turn it on. It runs on Testing only, and Production never contains it.

Searches and rooms cover Tokyo and Seoul. The provider refuses any other city with `ERR_INVALID_LOCATION`. An `EXACT` search needs every criterion to match. A search without `matchMode` gets the older matching, where one matching criterion is enough. `FULL_TEXT_V1` is not supported.

## Search and rooms

For a search, type the phrase as the hotel name. For rooms, open the hotel.

| Case | Search phrase | Hotel, Tokyo / Seoul | Expected result |
| --- | --- | --- | --- |
| No answer | `test no answer` | Mori Retreat / Sori Retreat | Unavailable |
| Slow, 3 seconds | `test slow answer` | None | The city's hotels, after a retry |
| Too late, 10 seconds | `test late answer` | Aoi Residence / Bom Residence | Unavailable, and the late reply is ignored |
| Sent twice | `test repeated answer` | Kumo House / Dalsoop House | Normal, with nothing shown twice |

A dated room list and a price quote carry the same Premium offer. Bunk rooms have none.

## Bookings

These cases need `FIXTURE_BOOKINGS=true` and Commerce's own Provider Portal link. The hotel name follows the city's name.

| Hotel in Japan | Hotel in South Korea | What happens |
| --- | --- | --- |
| Nami Hostel | Nabi Hostel | The hotel declines after about 15 seconds. The payment is refunded. |
| Tsubaki Villa | Haebit Villa | The hotel confirms after about 15 seconds and cancels 30 seconds later. The payment is refunded. |
| Hikari Suites | Haneul Suites | The hotel never decides. The booking waits until the customer cancels. |
| Kiri Guesthouse | Nuri Guesthouse | The price arrives after 10 seconds, too late, so no booking can start. |
| Sora Inn | Boram Inn | The replies to the booking and to a cancellation get lost. Commerce recovers from the status and the outcome. |
| Kumo House | Dalsoop House | Every message arrives twice. The booking and the payment must still happen once. |
| Any other | Any other | The hotel confirms after about 15 seconds. |

The length of the stay adds a delivery problem at any of these hotels:

| Nights | What happens |
| --- | --- |
| 3 | The hotel's decisions arrive newest first. At Tsubaki Villa or Haebit Villa the cancellation comes before the confirmation, so the payment is refunded and never released. |
| 4 | Booking and cancellation replies take 25 seconds and status replies take 5. The hotel's confirmation arrives before them, and the booking must still happen once. |

Mori Retreat, Sori Retreat, Aoi Residence and Bom Residence cannot be booked, because their room lists never arrive in time. Kumo House and Dalsoop House have no free rooms on weekend stays.

A customer can cancel while the booking waits or after it is confirmed.

After a restart the provider reads the request topics again and reaches the same prices, booking IDs and decisions. It then sends every decision again, and Commerce ignores the ones it already has. This has limits:

- A reply that was still waiting to be sent is lost with the restart. Commerce asks for the status again with the original booking and key.
- It forgets a booking when its messages expire after about seven days. A paid cancellation is kept longer, in its own topic.
- Changing a sample price or a hotel's behaviour also changes how older bookings are read. Settle open bookings on Testing first.
- Bookings do not reduce the number of free rooms.

## Event suggestions

With `FIXTURE_EVENTS=true` the provider suggests the two best rated sample hotels with free rooms for a saved event in Tokyo or Seoul. The ratings are invented. Put a phrase anywhere in the event's name:

| Phrase in the event name | What happens |
| --- | --- |
| `test no rooms` | `NO_AVAILABLE_PROVIDERS` |
| `test unknown location` | `INVALID_LOCATION` |
| `test no answer` | No reply. Event asks four times, one minute apart. |
| `test slow answer` | The reply comes after 3 seconds. |
| `test late answer` | Each reply comes after 70 seconds, when Event has already asked again. |
| `test repeated answer` | The reply comes twice. |
