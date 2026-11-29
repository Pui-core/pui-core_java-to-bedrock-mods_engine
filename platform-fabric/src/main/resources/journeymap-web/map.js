const token = location.hash.slice(1);
const canvas = document.querySelector("canvas");
const map = document.querySelector(".map");
const status = document.querySelector("[role=status]");
const context = canvas.getContext("2d");
const cellSize = 10;

window.addEventListener("hashchange", () => location.reload());

function showStatus(message) {
  map.hidden = true;
  status.hidden = false;
  if (status.textContent !== message) status.textContent = message;
}

function drawFrame({ width, terrain, markers }) {
  const size = width * cellSize;
  if (canvas.width !== size) {
    canvas.width = size;
    canvas.height = size;
  }
  for (let index = 0; index < terrain.length; index++) {
    const x = (index % width) * cellSize;
    const y = Math.floor(index / width) * cellSize;
    context.fillStyle = "#" + terrain[index].toString(16).padStart(6, "0");
    context.fillRect(x, y, cellSize, cellSize);
  }
  for (let index = 0; index < markers.length; index++) {
    if (markers[index] === 0) continue;
    const x = (index % width + 0.5) * cellSize;
    const y = (Math.floor(index / width) + 0.5) * cellSize;
    drawMarker(markers[index], x, y);
  }
  map.hidden = false;
  status.hidden = true;
}

function drawMarker(marker, x, y) {
  context.save();
  context.translate(x, y);
  context.beginPath();
  if (marker <= 8) {
    context.rotate((marker - 1) * Math.PI / 4);
    context.moveTo(0, -7);
    context.lineTo(5, 5);
    context.lineTo(0, 3);
    context.lineTo(-5, 5);
    context.closePath();
    context.fillStyle = "#ffe579";
  } else if (marker === 9) {
    context.moveTo(0, -4.5);
    context.lineTo(4.5, 0);
    context.lineTo(0, 4.5);
    context.lineTo(-4.5, 0);
    context.closePath();
    context.fillStyle = "#ff98d2";
  } else if (marker === 15) {
    // 死亡地点: 赤いバツ印
    context.moveTo(-4, -4);
    context.lineTo(4, 4);
    context.moveTo(4, -4);
    context.lineTo(-4, 4);
    context.lineWidth = 2.5;
    context.strokeStyle = "#ff3b30";
    context.stroke();
    context.restore();
    return;
  } else if (marker === 11) {
    context.rect(-3.5, -3.5, 7, 7);
    context.fillStyle = "#ffffff";
  } else {
    // 10: 共有地点、12: 敵対モブ、13: 動物、14: 村人
    context.arc(0, 0, marker === 10 ? 4 : 3, 0, 2 * Math.PI);
    context.fillStyle = { 12: "#ff3b30", 13: "#9dff4a", 14: "#c88cff" }[marker] ?? "#7ef0de";
  }
  context.lineWidth = 1.2;
  context.strokeStyle = "#152027";
  context.fill();
  context.stroke();
  context.restore();
}

async function refresh() {
  const started = performance.now();
  try {
    const response = await fetch("frame", {
      headers: { Authorization: "Bearer " + token },
      credentials: "omit",
      signal: AbortSignal.timeout(3000),
    });
    if (response.status === 404) {
      showStatus("リンクの期限が切れました。ワールド内で /jmbe web を実行してください。");
      return;
    }
    if (response.status === 204) {
      showStatus("この場所では地図を表示できません。");
    } else if (response.ok) {
      drawFrame(await response.json());
    } else {
      throw new Error(response.status);
    }
  } catch {
    showStatus("サーバーに再接続中…");
    setTimeout(refresh, 1000);
    return;
  }
  setTimeout(refresh, Math.max(0, 250 - (performance.now() - started)));
}

if (/^[0-9a-f-]{36}$/.test(token)) {
  refresh();
} else {
  showStatus("ワールド内で /jmbe web を実行し、表示されたリンクを開いてください。");
}
