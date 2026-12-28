--liquibase formatted sql
--changeset micronaut:include-all-create
CREATE TABLE native_image_include_all_test (marker VARCHAR(64) NOT NULL);
