--liquibase formatted sql
--changeset micronaut:include-all-insert
INSERT INTO native_image_include_all_test (marker) VALUES ('included');
