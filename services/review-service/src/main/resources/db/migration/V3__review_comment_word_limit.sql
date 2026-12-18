-- Apply once on each review primary after V2, with review writers stopped.
BEGIN;
SET LOCAL lock_timeout = '3s';

-- Translate the 24 Unicode White_Space code points other than U+0020 to
-- ordinary spaces. Using the explicit set keeps the rule independent of locale
-- and consistent with Java, including NBSP and the ideographic space.
ALTER TABLE review
    ADD CONSTRAINT review_comment_word_limit CHECK (
        regexp_count(
            translate(comment,
                U&'\0009\000A\000B\000C\000D\0085\00A0\1680\2000\2001\2002\2003\2004\2005\2006\2007\2008\2009\200A\2028\2029\202F\205F\3000',
                repeat(' ', 24)),
            '[^ ]+') <= 1000
    ),
    DROP CONSTRAINT review_comment_check;
COMMIT;
