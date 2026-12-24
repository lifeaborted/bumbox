# Custom Discs — единая точка входа для сборки в WSL/Linux.
# Инструменты и рабочая копия живут вне Windows-диска, см. scripts/bootstrap.sh.

SHELL := /usr/bin/env bash
.DEFAULT_GOAL := help

TOOLCHAIN_DIR ?= $(HOME)/.local/share/customdiscs-toolchain
WORK_DIR ?= $(HOME)/work/customdiscs
export TOOLCHAIN_DIR WORK_DIR

.PHONY: help setup assets build test check jar sync clean run-client

help:
	@printf '%s\n' \
	  'Custom Discs — сборка в WSL:' \
	  '  make setup       установить локальные JDK 21 и Gradle 8.8 в ~/.local/share/customdiscs-toolchain' \
	  '  make assets      перегенерировать текстуры бумбокса и проигрывателя' \
	  '  make build       собрать мод; готовый JAR появится в dist/' \
	  '  make test        запустить модульные тесты DSP и модели данных' \
	  '  make check       test + сборка + проверка содержимого JAR' \
	  '  make run-client  запустить клиент Minecraft из нативной копии WSL' \
	  '  make sync        только синхронизировать исходники в ~/work/customdiscs' \
	  '  make clean       очистить нативную сборку и dist/' \
	  '' \
	  'Переменные: TOOLCHAIN_DIR, WORK_DIR (переопределяются в командной строке).'

setup:
	@bash scripts/bootstrap.sh

assets:
	@python3 tools/generate_boombox_texture.py
	@python3 tools/generate_record_player_texture.py

build:
	@bash scripts/bootstrap.sh --quiet
	@bash scripts/build.sh build

test:
	@bash scripts/bootstrap.sh --quiet
	@bash scripts/build.sh test

check:
	@bash scripts/bootstrap.sh --quiet
	@bash scripts/build.sh check

jar: build

sync:
	@bash scripts/build.sh sync

clean:
	@bash scripts/build.sh clean

run-client:
	@bash scripts/bootstrap.sh --quiet
	@bash scripts/build.sh runClient
