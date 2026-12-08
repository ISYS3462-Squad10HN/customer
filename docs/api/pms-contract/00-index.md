---
tags: [moc, pms-contract, api-contract, pms]
aliases: [PMS Contract, PMS API Contract]
---
# PMS Contract — Mục lục

> [!abstract] Phạm vi
> API contract của PMS giữa Squad 9 và Squad 10: các message Kafka mà từng portal gửi tới PMS và nhận lại. Thầy trả lời ngày 23/11: "This will be another API contract that you develop with the other squad. Each of you keep a copy of your PMS contract in your repository." Mỗi phần do team xây module tương ứng viết, và chỉ thành "Đã chốt" khi cả hai squad xác nhận.

**Điều hướng:** ⬆ [[technical-documents/00-index|Technical Documents]]

## 📚 Danh sách

| # | Tài liệu | Nội dung |
|---|---|---|
| 01 | [[technical-documents/pms-contract/01-search-operations\|Search operations]] | Phần tìm phòng (draft 0.2, T65, Team 18): danh sách city của squad kia, tìm provider, chi tiết provider, danh sách phòng và chi tiết phòng qua module Listing Search; tìm không theo ngày (K70). Squad 9 đề xuất, chờ Squad 10 xác nhận |
| 02 | [[technical-documents/pms-contract/02-booking-operations\|Booking operations]] | Phần đặt phòng (draft 0.1, T66, Team 18): hỏi giá, đặt, huỷ phòng của squad kia và outcome qua module Booking Relay; khách trả tiền ở portal của mình, squad chủ phòng ghi `PARTNER_COLLECTED`; câu trả lời `OUTCOME_UNKNOWN` khi chưa biết kết quả (K81 đến K85). Squad 9 đề xuất, chờ Squad 10 xác nhận |
| 03 | [[technical-documents/pms-contract/03-provider-portal-operations\|Provider Portal operations]] | Phần Provider Portal (draft 0.1, Team 17): Provider Portal publish và gỡ phòng (Listing Publication), Booking Relay chuyển hỏi giá, đặt, huỷ tới Provider Portal chủ phòng và nhận quyết định của lễ tân, tóm tắt rating đối tác (Rating Sharing); `details.keyClosed` cho `BOOKING_NOT_FOUND` cuối cùng. Squad 10 chưa review |

## 🔗 Liên kết kiến thức
- [[design-rationales/01-pms-plan|PMS Plan]]
- [[assignment-requirements/pms-requirements/01-pms-requirements|PMS Requirements]]
- [[technical-documents/00-index|Technical Documents]]
